#include <cstdio>
#include <cstdint>
#include <string>
#include <vector>
#include <chrono>
extern "C" void* s9_open(const char*, const char*, int);
extern "C" int s9_convert(void*, const uint16_t*, int, const uint16_t*, int, int, uint16_t*, int, int32_t*, int32_t*, int, int*);
static std::u16string u16(const char* s){std::u16string o;std::string in(s);for(size_t i=0;i<in.size();){unsigned c=(unsigned char)in[i];unsigned cp;int n;if(c<0x80){cp=c;n=1;}else if(c<0xE0){cp=c&31;n=2;}else if(c<0xF0){cp=c&15;n=3;}else{cp=c&7;n=4;}for(int k=1;k<n;k++)cp=(cp<<6)|((unsigned char)in[i+k]&63);i+=n;o.push_back(char16_t(cp));}return o;}
static std::string u8(const uint16_t* p,size_t n){std::string o;for(size_t i=0;i<n;i++){unsigned c=p[i];if(c<0x80)o+=char(c);else if(c<0x800){o+=char(0xC0|c>>6);o+=char(0x80|(c&63));}else{o+=char(0xE0|c>>12);o+=char(0x80|((c>>6)&63));o+=char(0x80|(c&63));}}return o;}
int main(int argc,char**argv){
  int th=argc>3?atoi(argv[3]):2;
  auto t0=std::chrono::steady_clock::now();
  void*h=s9_open(argv[1],argv[2],th); if(!h){puts("open failed");return 2;}
  printf("open %.0f ms threads=%d\n",std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-t0).count(),th);
  const char* tests[][2]={{"","きょうはいいてんきです"},{"","わたしはがっこうにいきます"},{"","きしゃのきしゃがきしゃできしゃした"},{"昨日は雨だったけど、","きょうははれた"},{"","へんかん"},{"","にほんごにゅうりょく"},{"","かれはきかいをつかってきかいなじけんをかいけつした"}};
  std::vector<uint16_t> out(1<<14); std::vector<int32_t> e(256),l(256);
  for(int rep=0;rep<2;rep++) for(auto&t:tests){auto c=u16(t[0]),k=u16(t[1]);int ns=0;
    auto a=std::chrono::steady_clock::now();
    int r=s9_convert(h,(const uint16_t*)c.data(),c.size(),(const uint16_t*)k.data(),k.size(),3,out.data(),out.size(),e.data(),l.data(),256,&ns);
    double ms=std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-a).count();
    if(rep==0||true){printf("%s[%s] %.1fms ->",t[0],t[1],ms);size_t st=0;for(int i=0;i<r;i++){size_t en=st;while(out[en])en++;printf(" %d:%s",i+1,u8(out.data()+st,en-st).c_str());st=en+1;}printf(" | segs");for(int i=0;i<ns;i++)printf(" %d/%d",e[i],l[i]);puts("");}
  }
}
