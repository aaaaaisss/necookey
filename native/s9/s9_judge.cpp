// necookey: S9 「判定」口（2026-12-29）。古典が作った文 text を S9 のラティスの上でたどり、文の語ごとに
//   margin = 「その語（同じ読みの区間・同じ表記）を通る最良経路のコスト」−「全体の最良経路のコスト」
// を出す（モデルの点込み、kkc_convert の always-model と同じ式: beta*辞書コスト − 1000*u ＋ gamma*接続）。
// 0 なら S9 もその語を選ぶ。大きいほど「S9 から見てその語はありえない」。AI の候補文は作らず、古典の文だけから出る。
// オフライン評価: work/judge_compare（651 文、margin ≥ 約4,700 で壊し 0・直し 48）。
// エンジンの中身（edges / encode / scores）に触るため engine.cpp をこの翻訳単位に取り込む
// （build-android.sh は engine.cpp の代わりにこれをコンパイルする）。
#include "engine.cpp"

// 返り値: text の経路の語数（たどれなければ 0、失敗は負）。ends[i] = 語 i の読みの終わり、margins[i] = 語 i の margin。
extern "C" __attribute__((visibility("default"))) int s9_judge_engine(kkc_engine* e, const uint16_t* ctx, int nctx,
                                                                      const uint16_t* kana, int nk, const uint16_t* text,
                                                                      int nt, int32_t* ends, double* margins, int cap) {
    if (!e || nk <= 0 || nt <= 0 || cap <= 0) return -1;
    const Model& M = e->m;
    const Lex& L = e->lex;
    const ustr r = from16(kana, size_t(nk));
    const ustr t = from16(text, size_t(nt));
    const int n = int(r.size());
    const int G = int(t.size());
    ustr c = from16(ctx, size_t(nctx));
    std::vector<Edge> E = edges(L, r, &e->user, nullptr);
    kata_continuation_edges(L, c, r, E);
    kanji_continuation_edges(L, c, r, E);
    if (M.n_user > 0 || M.n_style > 0) personalize(e, E);
    if (int(c.size()) > M.ctx) c = c.substr(c.size() - size_t(M.ctx));
    std::vector<int> tok, seg;
    for (char32_t ch : c) { tok.push_back(M.vid(ch)); seg.push_back(0); }
    tok.push_back(SEP); seg.push_back(0);
    const int rstart = int(tok.size());
    for (char32_t ch : r) { tok.push_back(M.vid(ch)); seg.push_back(1); }
    if (M.draft) {
        ustr dr = best_path(L, E, n);
        const int room = M.max_len - int(tok.size()) - 1;
        const int lim = std::min(M.draft_max, std::max(room, 0));
        if (int(dr.size()) > lim) dr.resize(size_t(lim));
        if (room > 0) {
            tok.push_back(SEP); seg.push_back(2);
            for (char32_t ch : dr) { tok.push_back(M.vid(ch)); seg.push_back(2); }
        }
    }
    if (int(tok.size()) > M.max_len) return -3;
    encode(e, tok, seg);
    std::vector<float> u;
    scores(e, rstart, n, E, u);
    const int Mn = int(E.size());
    std::vector<double> own(static_cast<size_t>(Mn));
    for (int i = 0; i < Mn; i++) own[size_t(i)] = double(float(M.beta * E[size_t(i)].cost) - 1000.0f * u[size_t(i)]);
    auto conn = [&](int a, int b) { return double(M.gamma) * L.conn(a, b); };
    std::vector<std::vector<int>> bs(size_t(n) + 1), be(size_t(n) + 1);
    for (int i = 0; i < Mn; i++) { bs[size_t(E[size_t(i)].s)].push_back(i); be[size_t(E[size_t(i)].e)].push_back(i); }
    const double INF = 1e18;
    std::vector<double> fw(size_t(Mn), INF), bw(size_t(Mn), INF);
    for (int p = 0; p < n; p++)
        for (int i : bs[size_t(p)]) {
            if (p == 0) { fw[size_t(i)] = conn(0, E[size_t(i)].lid) + own[size_t(i)]; continue; }
            double b = INF;
            for (int j : be[size_t(p)]) if (fw[size_t(j)] < INF) b = std::min(b, fw[size_t(j)] + conn(E[size_t(j)].rid, E[size_t(i)].lid));
            if (b < INF) fw[size_t(i)] = b + own[size_t(i)];
        }
    for (int p = n; p > 0; p--)
        for (int i : be[size_t(p)]) {
            if (p == n) { bw[size_t(i)] = conn(E[size_t(i)].rid, 0); continue; }
            double b = INF;
            for (int j : bs[size_t(p)]) if (bw[size_t(j)] < INF) b = std::min(b, conn(E[size_t(i)].rid, E[size_t(j)].lid) + own[size_t(j)] + bw[size_t(j)]);
            bw[size_t(i)] = b;
        }
    double best = INF;
    for (int i : be[size_t(n)]) if (fw[size_t(i)] < INF) best = std::min(best, fw[size_t(i)] + bw[size_t(i)]);
    if (best >= INF) return 0;
    // 文 t を通る最良経路（(エッジ, 文の位置) の DP）
    const size_t W = size_t(G) + 1;
    std::vector<double> F(size_t(Mn) * W, INF);
    std::vector<long> pv(size_t(Mn) * W, -1);
    std::vector<std::vector<std::pair<int, int>>> en(size_t(n) + 1);   // 読みの位置 -> (エッジ, その後の文の位置)
    for (int p = 0; p < n; p++)
        for (int i : bs[size_t(p)]) {
            const Edge& x = E[size_t(i)];
            if (x.surf.empty()) continue;
            if (p == 0) {
                if (starts_with(t, 0, x.surf)) {
                    F[size_t(i) * W] = conn(0, x.lid) + own[size_t(i)];
                    en[size_t(x.e)].push_back({i, int(x.surf.size())});
                }
                continue;
            }
            for (auto& [j, k] : en[size_t(p)]) {
                if (k >= G || !starts_with(t, size_t(k), x.surf)) continue;
                const size_t jk = size_t(j) * W + size_t(k - int(E[size_t(j)].surf.size()));
                const double cc = F[jk] + conn(E[size_t(j)].rid, x.lid) + own[size_t(i)];
                double& ff = F[size_t(i) * W + size_t(k)];
                if (cc < ff) {
                    if (ff >= INF) en[size_t(x.e)].push_back({i, k + int(x.surf.size())});
                    ff = cc;
                    pv[size_t(i) * W + size_t(k)] = long(jk);
                }
            }
        }
    double bc = INF;
    long bl = -1;
    for (auto& [j, k] : en[size_t(n)]) {
        if (k != G) continue;
        const size_t jk = size_t(j) * W + size_t(k - int(E[size_t(j)].surf.size()));
        const double cc = F[jk] + conn(E[size_t(j)].rid, 0);
        if (cc < bc) { bc = cc; bl = long(jk); }
    }
    if (bl < 0) return 0;   // 文が S9 のラティスに無い（ユーザー辞書の語など）: 判定しない
    std::vector<int> path;
    for (long q = bl; q >= 0; q = pv[size_t(q)]) path.push_back(int(q / long(W)));
    std::reverse(path.begin(), path.end());
    if (int(path.size()) > cap) return -2;
    for (size_t q = 0; q < path.size(); q++) {
        const Edge& x = E[size_t(path[q])];
        double thr = INF;   // 同じ区間・同じ表記の辺を通る最良
        for (int i : bs[size_t(x.s)])
            if (E[size_t(i)].e == x.e && E[size_t(i)].surf == x.surf && fw[size_t(i)] < INF && bw[size_t(i)] < INF)
                thr = std::min(thr, fw[size_t(i)] + bw[size_t(i)]);
        ends[q] = x.e;
        margins[q] = thr >= INF ? 1e9 : thr - best;
    }
    return int(path.size());
}
