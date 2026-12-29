// Hark案A: コーパス自己変換 offset 学習器（影評価専用、2026-12-29）。
// 古典コスト（adjustedScore + 接続コスト）への補正 offset を、
// margin loss (c=0.2) 構造化パーセプトロン（平均化、shrink 0.999、clip +-2、
// 既存 teacher_score_probe.train_fold と同 semantics）で学習する。
// 素性は phi_base (multi_teacher_shadow.edge_phi) + rich_nocls のうち
// 先生・画面・古典経路に依存しないもの（pattern/pos/costpc/ratio/prev/next）。
// exnerpc・in_screen・古典/seg素性は先生なしのため入れない。
// 素性は FNV ハッシュで 2^18 バケットへ潰す（衝突は許容、影評価）。
//
// 使い方:
//   corpus_offset_train train   items.tsv lattice.tsv conn.tsv weights.out epochs lr margin [allowlist.txt]
//   corpus_offset_train predict items.tsv lattice.tsv conn.tsv weights.in  out.tsv [alpha]
// items.tsv: id \t reading \t gold1|gold2 [\t base]
// lattice/conn は RootMeasureTest のダンプ形式（id順にグループ化されている前提）。
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

static const int BUCKETS = 1 << 18;

static std::vector<uint32_t> decode(const std::string& s) {
    std::vector<uint32_t> out;
    for (size_t i = 0; i < s.size();) {
        unsigned char c = s[i];
        uint32_t cp; int len;
        if (c < 0x80) { cp = c; len = 1; }
        else if ((c & 0xE0) == 0xC0) { cp = c & 0x1F; len = 2; }
        else if ((c & 0xF0) == 0xE0) { cp = c & 0x0F; len = 3; }
        else { cp = c & 0x07; len = 4; }
        for (int j = 1; j < len && i + j < s.size(); j++)
            cp = (cp << 6) | (s[i + j] & 0x3F);
        out.push_back(cp);
        i += len;
    }
    return out;
}

static bool isKanji(uint32_t c) {
    return (c >= 0x3400 && c <= 0x4DBF) || (c >= 0x4E00 && c <= 0x9FFF) ||
           (c >= 0xF900 && c <= 0xFAFF) || c == 0x3005;
}
static bool isKata(uint32_t c) { return (c >= 0x30A1 && c <= 0x30FA) || c == 0x30FC; }
static bool isHira(uint32_t c) { return c >= 0x3041 && c <= 0x3096; }
static bool isDigit(uint32_t c) {
    return (c >= '0' && c <= '9') || (c >= 0xFF10 && c <= 0xFF19);
}

struct Hasher {
    uint64_t h = 1469598103934665603ULL;
    void add(const char* s) {
        for (; *s; s++) { h ^= (unsigned char)*s; h *= 1099511628211ULL; }
    }
    void addCp(uint32_t c) { h ^= c + 0x9E3779B9ULL; h *= 1099511628211ULL; }
    void addInt(int v) { h ^= (uint64_t)(v + 1000); h *= 1099511628211ULL; }
    int bucket() const { return (int)(h & (BUCKETS - 1)); }
};

struct Item {
    std::string id, reading;
    std::vector<uint32_t> rd;
    std::vector<std::vector<uint32_t>> golds;
    std::vector<std::string> goldStrs;
};

struct Node {
    int start, end, cost, l, r;
    std::string surf;
    std::vector<uint32_t> surfCp;
    std::vector<uint32_t> surfNorm;  // gold照合用（全角ASCII等を寄せる）
    std::vector<int> feats;
};

// NFKCの近似: 全角ASCII・全角空白を半角へ（？/! 等の照合用）
static std::vector<uint32_t> normalizeCp(const std::vector<uint32_t>& in) {
    std::vector<uint32_t> out;
    for (uint32_t c : in) {
        if (c >= 0xFF01 && c <= 0xFF5E) c -= 0xFEE0;
        else if (c == 0x3000) c = ' ';
        out.push_back(c);
    }
    return out;
}

static const char* COLLOQUIAL[] = {
    "んだけど", "んだよね", "んだよ", "じゃん", "ちゃう", "ちゃった",
    "てる", "てた", "てく", "だよ", "だね", "よね", "かも", "かな",
    "っす", "みたい", "っぽい", "すぎ", "くらい", "ほど", "なんて"};

static std::vector<int> nodeFeats(const Item& it, const Node& nd) {
    std::vector<int> f;
    auto push = [&](Hasher& h) { f.push_back(h.bucket()); };
    int s = nd.start, e = nd.end, n = (int)it.rd.size();
    std::vector<uint32_t> rd(it.rd.begin() + std::max(0, s),
                             it.rd.begin() + std::min(n, e));
    const auto& surf = nd.surfCp;
    // bias（ノード数への報酬）は更新回数が増えると際限なく育ち、
    // 1文字ずつの経路に崩れる。NK_NOBIAS=1 で外す（学習・予測共通）
    static const bool noBias = [] {
        const char* e = std::getenv("NK_NOBIAS");
        return e && e[0] == '1';
    }();
    if (!noBias) { Hasher h; h.add("bias"); push(h); }
    { Hasher h; h.add("len="); h.addInt(std::min(e - s, 6)); push(h); }
    bool hasKanji = false, hasKata = false, hasHira = false, hasDigit = false;
    for (uint32_t c : surf) {
        hasKanji |= isKanji(c); hasKata |= isKata(c);
        hasHira |= isHira(c); hasDigit |= isDigit(c);
    }
    // 既存 edge_phi の zip 対応（surface_kind=[kanji,kata,hira,digit] を
    // ('hira','kata','kanji','digit',...) に zip）をそのまま再現する。
    if (hasKanji) { Hasher h; h.add("type=hira"); push(h); }
    if (hasKata) { Hasher h; h.add("type=kata"); push(h); }
    if (hasHira) { Hasher h; h.add("type=kanji"); push(h); }
    if (hasDigit) { Hasher h; h.add("type=digit"); push(h); }
    if (surf == rd) { Hasher h; h.add("fallback_kana"); push(h); }
    if (surf.size() == 1 && isKanji(surf[0])) {
        Hasher h; h.add("single_kanji"); push(h);
    }
    if (hasDigit) { Hasher h; h.add("digit_surf"); push(h); }
    auto isParticle = [](uint32_t c) {
        return c == U'は' || c == U'が' || c == U'を' || c == U'に' ||
               c == U'へ' || c == U'と' || c == U'の' || c == U'も';
    };
    if (!rd.empty() && isParticle(rd.back())) {
        Hasher h; h.add("ends_particle"); push(h);
    }
    if (!rd.empty() && isParticle(rd.front())) {
        Hasher h; h.add("starts_particle"); push(h);
    }
    for (const char* pat : COLLOQUIAL) {
        auto pc = decode(pat);
        if (rd.size() > pc.size() &&
            std::equal(pc.begin(), pc.end(), rd.end() - pc.size())) {
            Hasher h; h.add("col="); h.add(pat); push(h);
            break;
        }
    }
    // rich pattern_feats
    if (hasKanji && !surf.empty() && surf.back() >= 0x3041 &&
        surf.back() <= 0x3093) {
        Hasher h; h.add("okuri"); push(h);
    }
    if (surf != rd && !surf.empty() &&
        std::all_of(surf.begin(), surf.end(),
                    [](uint32_t c) { return c >= 0x3041 && c <= 0x3093; })) {
        Hasher h; h.add("all_hira_diff"); push(h);
    }
    auto isSpecial = [](uint32_t c) {
        return c == U'ー' || c == U'っ' || c == U'ゃ' || c == U'ゅ' ||
               c == U'ょ' || c == U'ぁ' || c == U'ぃ' || c == U'ぅ' ||
               c == U'ぇ' || c == U'ぉ' || c == U'ゎ';
    };
    if (std::any_of(surf.begin(), surf.end(), isSpecial)) {
        Hasher h; h.add("surf_special"); push(h);
    }
    if (std::any_of(rd.begin(), rd.end(), isSpecial)) {
        Hasher h; h.add("rd_special"); push(h);
    }
    if (!surf.empty()) {
        { Hasher h; h.add("sf_first="); h.addCp(surf.front()); push(h); }
        { Hasher h; h.add("sf_last="); h.addCp(surf.back()); push(h); }
        if (surf.size() >= 2) {
            Hasher h; h.add("sf_suf2=");
            h.addCp(surf[surf.size() - 2]); h.addCp(surf.back()); push(h);
        }
    }
    if (rd.size() >= 2) {
        Hasher h; h.add("rd_suf2=");
        h.addCp(rd[rd.size() - 2]); h.addCp(rd.back()); push(h);
    }
    // rich_nocls other（exnerpc/in_screen 除く）
    if (s == 0) { Hasher h; h.add("pos_first"); push(h); }
    if (e == n) { Hasher h; h.add("pos_last"); push(h); }
    { Hasher h; h.add("posq"); h.addInt(std::min(4, 5 * s / std::max(n, 1))); push(h); }
    int rdlen = std::max(1, e - s);
    double cpc = (nd.cost / 1000.0) / rdlen;
    { Hasher h; h.add("costpc");
      h.addInt(cpc < 2 ? 0 : cpc < 4 ? 1 : cpc < 6 ? 2 : cpc < 8 ? 3
               : cpc < 10 ? 4 : 5); push(h); }
    if (nd.cost >= 8000 * rdlen) {
        Hasher h; h.add("cost_fallback"); push(h);
    }
    double ratio = (double)surf.size() / rdlen;
    { Hasher h; h.add("ratio");
      h.addInt(ratio < 0.5 ? 0 : ratio < 0.8 ? 1 : ratio < 1.0 ? 2
               : ratio == 1.0 ? 3 : ratio <= 1.5 ? 4 : 5); push(h); }
    if (s > 0) { Hasher h; h.add("prev_rd="); h.addCp(it.rd[s - 1]); push(h); }
    if (e < n) { Hasher h; h.add("next_rd="); h.addCp(it.rd[e]); push(h); }
    return f;
}

struct Lattice {
    std::vector<Node> nodes;  // 0=BOS, 1=EOS, 2..=通常ノード
    std::unordered_map<long long, int> conn;
    std::vector<std::vector<int>> byStart, byEnd;
    int n = 0;
    long long connMiss = 0;
    int connCost(int r, int l) {
        auto it = conn.find(((long long)r << 32) | (unsigned int)l);
        if (it == conn.end()) { connMiss++; return 30000; }
        return it->second;
    }
};

// Viterbi: minimize sum(cost + conn - 1000*offset + aug[node])
// 戻り値: 経路ノードidx列（BOS/EOS含む）、到達不可なら空
static std::vector<int> viterbi(Lattice& lat, const std::vector<double>& off,
                                const std::vector<double>* aug) {
    int N = lat.nodes.size();
    const double INF = 1e18;
    std::vector<double> best(N, INF);
    std::vector<int> back(N, -1);
    best[0] = 0;
    // BOS end=0。位置順に処理: pos に終わるノードが確定済みの前提で
    // pos から始まるノードを緩和する。
    for (int pos = 0; pos <= lat.n; pos++) {
        if (pos >= (int)lat.byStart.size()) break;
        for (int ci : lat.byStart[pos]) {
            const Node& cur = lat.nodes[ci];
            double nodeCost = cur.cost - 1000.0 * off[ci] +
                              (aug ? (*aug)[ci] : 0.0);
            double bv = INF; int bp = -1;
            if (pos < (int)lat.byEnd.size()) {
                for (int pi : lat.byEnd[pos]) {
                    if (best[pi] >= INF / 2) continue;
                    double v = best[pi] + lat.connCost(lat.nodes[pi].r, cur.l);
                    if (v < bv) { bv = v; bp = pi; }
                }
            }
            if (bp >= 0) { best[ci] = bv + nodeCost; back[ci] = bp; }
        }
    }
    if (best[1] >= INF / 2) return {};
    std::vector<int> path;
    for (int cur = 1; cur >= 0; cur = back[cur]) {
        path.push_back(cur);
        if (cur == 0) break;
    }
    std::reverse(path.begin(), path.end());
    return path;
}

// gold表記への最安タイリング（古典コストのみ、offsetなし）
static std::vector<int> goldPath(Lattice& lat, const Item& it,
                                 std::string* usedGold) {
    std::vector<int> bestPath;
    double bestCost = 1e18;
    for (size_t gi = 0; gi < it.golds.size(); gi++) {
        const auto gold = normalizeCp(it.golds[gi]);
        // state (pos, gpos) -> (cost, node, prevStateKey)
        struct St { double cost; int node; long long prev; };
        std::unordered_map<long long, St> states;
        auto key = [&](int pos, int gpos) {
            return ((long long)pos << 32) | (unsigned int)gpos;
        };
        states[key(0, 0)] = {0, 0, -1};
        for (int pos = 0; pos <= lat.n; pos++) {
            // この pos の state を集める
            std::vector<std::pair<int, St>> cur;
            for (auto& kv : states) {
                if ((int)(kv.first >> 32) == pos)
                    cur.push_back({(int)(kv.first & 0xffffffff), kv.second});
            }
            if (pos >= (int)lat.byStart.size()) continue;
            for (auto& [gpos, st] : cur) {
                for (int ci : lat.byStart[pos]) {
                    const Node& nd = lat.nodes[ci];
                    int ng;
                    if (ci == 1) {  // EOS
                        if (gpos != (int)gold.size()) continue;
                        ng = gpos;
                    } else {
                        if (gpos + (int)nd.surfNorm.size() > (int)gold.size())
                            continue;
                        if (!std::equal(nd.surfNorm.begin(), nd.surfNorm.end(),
                                        gold.begin() + gpos))
                            continue;
                        ng = gpos + nd.surfNorm.size();
                    }
                    double v = st.cost +
                               lat.connCost(lat.nodes[st.node].r, nd.l) +
                               nd.cost;
                    long long k = key(nd.end, ng);
                    auto itr = states.find(k);
                    if (itr == states.end() || v < itr->second.cost)
                        states[k] = {v, ci, key(pos, gpos)};
                }
            }
        }
        auto itr = states.find(key(lat.n + 1, (int)gold.size()));
        if (itr == states.end() || itr->second.node != 1) continue;
        if (itr->second.cost >= bestCost) continue;
        bestCost = itr->second.cost;
        std::vector<int> path;
        long long k = key(lat.n + 1, (int)gold.size());
        while (true) {
            auto& st = states[k];
            path.push_back(st.node);
            if (st.node == 0) break;
            k = st.prev;
        }
        std::reverse(path.begin(), path.end());
        bestPath = path;
        if (usedGold) *usedGold = it.goldStrs[gi];
    }
    return bestPath;
}

static std::vector<std::string> splitTab(const std::string& line) {
    std::vector<std::string> out;
    size_t p = 0;
    while (true) {
        size_t q = line.find('\t', p);
        if (q == std::string::npos) { out.push_back(line.substr(p)); break; }
        out.push_back(line.substr(p, q - p));
        p = q + 1;
    }
    return out;
}

struct GroupReader {
    std::ifstream in;
    std::string nextLine;
    bool hasNext = false;
    explicit GroupReader(const char* path) : in(path) {
        if (std::getline(in, nextLine)) hasNext = true;
    }
    // id の行を全部返す（ファイルは id 順グループ前提、順序は問わない）
    std::vector<std::string> take(const std::string& id) {
        std::vector<std::string> rows;
        while (hasNext) {
            auto p = nextLine.find('\t');
            if (nextLine.compare(0, p, id) != 0) break;
            rows.push_back(nextLine);
            hasNext = (bool)std::getline(in, nextLine);
        }
        return rows;
    }
    std::string peekId() {
        if (!hasNext) return "";
        auto p = nextLine.find('\t');
        return nextLine.substr(0, p);
    }
    void skipGroup() {
        std::string id = peekId();
        if (!id.empty()) take(id);
    }
};

// タブ区切り行から idx 番目のフィールド位置を返す（高速パース用）
static bool fieldPos(const std::string& line, int idx, size_t& b, size_t& e) {
    b = 0;
    for (int i = 0; i < idx; i++) {
        b = line.find('\t', b);
        if (b == std::string::npos) return false;
        b++;
    }
    e = line.find('\t', b);
    if (e == std::string::npos) e = line.size();
    return true;
}
static int fieldInt(const std::string& line, int idx) {
    size_t b, e;
    if (!fieldPos(line, idx, b, e)) return 0;
    return std::atoi(line.c_str() + b);
}

static Lattice buildLattice(const Item& it,
                            const std::vector<std::string>& latRows,
                            const std::vector<std::string>& connRows,
                            bool withFeats) {
    Lattice lat;
    lat.n = (int)it.rd.size();
    Node bos; bos.start = -1; bos.end = 0; bos.cost = 0; bos.l = 0; bos.r = 0;
    bos.surf = "BOS";
    Node eos; eos.start = lat.n; eos.end = lat.n + 1; eos.cost = 0;
    eos.l = 0; eos.r = 0; eos.surf = "EOS";
    lat.nodes.push_back(bos);
    lat.nodes.push_back(eos);
    // dedupe (start,end,surf,l,r) min cost
    std::unordered_map<std::string, int> seen;
    for (auto& line : latRows) {
        size_t b, e;
        if (!fieldPos(line, 9, b, e)) continue;
        if (line.compare(b, e - b, "BOS") == 0 ||
            line.compare(b, e - b, "EOS") == 0) continue;
        Node nd;
        nd.start = fieldInt(line, 1); nd.end = fieldInt(line, 2);
        if (!fieldPos(line, 4, b, e)) continue;
        nd.surf = line.substr(b, e - b);
        nd.cost = fieldInt(line, 5);
        nd.l = fieldInt(line, 6); nd.r = fieldInt(line, 7);
        if (nd.start < 0 || nd.end > lat.n || nd.start >= nd.end) continue;
        std::string k = std::to_string(nd.start) + "," +
                        std::to_string(nd.end) + "," + nd.surf + "," +
                        std::to_string(nd.l) + "," + std::to_string(nd.r);
        auto itr = seen.find(k);
        if (itr != seen.end()) {
            if (nd.cost < lat.nodes[itr->second].cost)
                lat.nodes[itr->second].cost = nd.cost;
            continue;
        }
        nd.surfCp = decode(nd.surf);
        nd.surfNorm = normalizeCp(nd.surfCp);
        seen[k] = lat.nodes.size();
        lat.nodes.push_back(std::move(nd));
    }
    for (auto& line : connRows) {
        long long k = ((long long)fieldInt(line, 1) << 32) |
                      (unsigned int)fieldInt(line, 2);
        lat.conn[k] = fieldInt(line, 3);
    }
    lat.byStart.assign(lat.n + 1, {});
    lat.byEnd.assign(lat.n + 1, {});
    lat.byEnd[0].push_back(0);
    lat.byStart[lat.n].push_back(1);
    for (int i = 2; i < (int)lat.nodes.size(); i++) {
        lat.byStart[lat.nodes[i].start].push_back(i);
        lat.byEnd[lat.nodes[i].end].push_back(i);
    }
    if (withFeats) {
        for (int i = 2; i < (int)lat.nodes.size(); i++)
            lat.nodes[i].feats = nodeFeats(it, lat.nodes[i]);
    }
    return lat;
}

static std::vector<Item> loadItems(const char* path) {
    std::vector<Item> items;
    std::ifstream in(path);
    std::string line;
    while (std::getline(in, line)) {
        if (line.empty()) continue;
        auto f = splitTab(line);
        if (f.size() < 3 || f[0] == "id") continue;
        Item it;
        it.id = f[0]; it.reading = f[1]; it.rd = decode(f[1]);
        std::stringstream ss(f[2]);
        std::string g;
        while (std::getline(ss, g, '|')) {
            if (!g.empty()) {
                it.golds.push_back(decode(g));
                it.goldStrs.push_back(g);
            }
        }
        items.push_back(std::move(it));
    }
    return items;
}

int main(int argc, char** argv) {
    if (argc < 6) {
        std::cerr << "usage: train|predict items lattice conn weights ...\n";
        return 1;
    }
    std::string mode = argv[1];
    auto items = loadItems(argv[2]);
    std::unordered_map<std::string, int> itemIdx;
    for (int i = 0; i < (int)items.size(); i++) itemIdx[items[i].id] = i;

    if (mode == "train") {
        int epochs = std::atoi(argv[6]);
        double lr = std::atof(argv[7]);
        double margin = std::atof(argv[8]);  // score単位（0.2）
        // shrink は更新回数に比例して効くため、データ規模で調整する
        // （既存 semantics は 0.999。5万文では g が潰れて平均化が壊れる）
        double shrink = argc > 9 ? std::atof(argv[9]) : 0.999;
        std::unordered_set<std::string> allow;
        bool useAllow = argc > 10;
        if (useAllow) {
            std::ifstream in(argv[10]);
            std::string s;
            while (in >> s) allow.insert(s);
        }
        std::vector<double> w(BUCKETS, 0), wsum(BUCKETS, 0), lastCum(BUCKETS, 0);
        double g = 1.0, cumg = 0.0;
        long long step = 0, updates = 0, skipped = 0, used = 0;
        for (int ep = 0; ep < epochs; ep++) {
            GroupReader latR(argv[3]), connR(argv[4]);
            while (!latR.peekId().empty()) {
                std::string id = latR.peekId();
                auto latRows = latR.take(id);
                std::vector<std::string> connRows;
                while (!connR.peekId().empty() && connR.peekId() != id)
                    connR.skipGroup();
                if (connR.peekId() == id) connRows = connR.take(id);
                auto itr = itemIdx.find(id);
                if (itr == itemIdx.end()) continue;
                if (useAllow && !allow.count(id)) continue;
                const Item& it = items[itr->second];
                Lattice lat = buildLattice(it, latRows, connRows, true);
                std::string usedGold;
                auto gold = goldPath(lat, it, &usedGold);
                if (gold.empty()) { skipped++; continue; }
                used++;
                std::unordered_set<int> goldSet(gold.begin(), gold.end());
                std::vector<double> off(lat.nodes.size(), 0), aug(lat.nodes.size(), 0);
                for (size_t i = 2; i < lat.nodes.size(); i++) {
                    double v = 0;
                    for (int b : lat.nodes[i].feats) v += w[b];
                    off[i] = g * v;
                    if (!goldSet.count((int)i)) aug[i] = -margin * 1000.0;
                }
                auto pred = viterbi(lat, off, &aug);
                std::string predSurf;
                for (int ni : pred)
                    if (ni >= 2) predSurf += lat.nodes[ni].surf;
                if (!pred.empty() &&
                    normalizeCp(decode(predSurf)) !=
                        normalizeCp(decode(usedGold))) {
                    std::unordered_map<int, double> delta;
                    for (int ni : gold)
                        if (ni >= 2)
                            for (int b : lat.nodes[ni].feats) delta[b] += lr;
                    for (int ni : pred)
                        if (ni >= 2)
                            for (int b : lat.nodes[ni].feats) delta[b] -= lr;
                    double gNew = g * shrink;
                    for (auto& [b, d] : delta) {
                        if (d == 0) continue;
                        wsum[b] += w[b] * (cumg - lastCum[b]);
                        lastCum[b] = cumg;
                        double actual = (g * w[b] + d) * shrink;
                        actual = std::max(-2.0, std::min(2.0, actual));
                        w[b] = actual / gNew;
                    }
                    g = gNew;
                    updates++;
                }
                step++;
                cumg += g;
            }
            std::cerr << "epoch " << ep << " used=" << used
                      << " skipped(no gold path)=" << skipped
                      << " updates=" << updates << "\n";
        }
        std::ofstream out(argv[5]);
        int nz = 0;
        // NK_FINAL=1: 平均化せず最終重みを出す（shrink を重み減衰として使う場合）
        const char* ef = std::getenv("NK_FINAL");
        bool finalW = ef && ef[0] == '1';
        for (int b = 0; b < BUCKETS; b++) {
            double avg = finalW ? g * w[b]
                                : (wsum[b] + w[b] * (cumg - lastCum[b])) /
                                      std::max<long long>(step, 1);
            if (avg != 0) { out << b << "\t" << avg << "\n"; nz++; }
        }
        std::cerr << "weights nonzero=" << nz << " steps=" << step << "\n";
        return 0;
    }

    if (mode == "predict") {
        std::vector<double> w(BUCKETS, 0);
        {
            std::ifstream in(argv[5]);
            int b; double v;
            while (in >> b >> v) if (b >= 0 && b < BUCKETS) w[b] = v;
        }
        double alpha = argc > 7 ? std::atof(argv[7]) : 1.0;
        std::ofstream out(argv[6]);
        GroupReader latR(argv[3]), connR(argv[4]);
        long long done = 0, noPath = 0, connMiss = 0;
        std::unordered_set<std::string> seenIds;
        while (!latR.peekId().empty()) {
            std::string id = latR.peekId();
            auto latRows = latR.take(id);
            std::vector<std::string> connRows;
            while (!connR.peekId().empty() && connR.peekId() != id)
                connR.skipGroup();
            if (connR.peekId() == id) connRows = connR.take(id);
            auto itr = itemIdx.find(id);
            if (itr == itemIdx.end()) continue;
            seenIds.insert(id);
            const Item& it = items[itr->second];
            Lattice lat = buildLattice(it, latRows, connRows, true);
            std::vector<double> off(lat.nodes.size(), 0);
            for (size_t i = 2; i < lat.nodes.size(); i++) {
                double v = 0;
                for (int b : lat.nodes[i].feats) v += w[b];
                off[i] = alpha * v;
            }
            auto pred = viterbi(lat, off, nullptr);
            connMiss += lat.connMiss;
            std::string surf;
            std::string bounds;
            for (int ni : pred) {
                if (ni >= 2) {
                    surf += lat.nodes[ni].surf;
                    if (!bounds.empty()) bounds += ",";
                    bounds += std::to_string(lat.nodes[ni].start) + "-" +
                              std::to_string(lat.nodes[ni].end);
                }
            }
            if (pred.empty()) noPath++;
            out << id << "\t" << surf << "\t" << bounds << "\n";
            done++;
        }
        std::cerr << "predict done=" << done << " noPath=" << noPath
                  << " connMiss=" << connMiss
                  << " missingItems=" << (items.size() - seenIds.size())
                  << "\n";
        return 0;
    }
    std::cerr << "unknown mode\n";
    return 1;
}
