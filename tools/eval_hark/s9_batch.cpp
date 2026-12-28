// S9 batch runner: stdin TSV "id\tctx\tkana" -> stdout "id\ttop1\tmargin\tspans"
// spans: word surfaces joined by '/', each followed by :spanMargin
#include <cstdio>
#include <cstdint>
#include <cstdlib>
#include <string>
#include <vector>
#include <iostream>
extern "C" void* s9_open(const char*, const char*, int);
extern "C" int s9_mark_spans(void*, const uint16_t*, int, const uint16_t*, int, int, int32_t*, int32_t*, int, uint16_t*, int, double*, double*);
static std::u16string u16(const std::string& in){std::u16string o;for(size_t i=0;i<in.size();){unsigned c=(unsigned char)in[i];unsigned cp;int n;if(c<0x80){cp=c;n=1;}else if(c<0xE0){cp=c&31;n=2;}else if(c<0xF0){cp=c&15;n=3;}else{cp=c&7;n=4;}for(int k=1;k<n;k++)cp=(cp<<6)|((unsigned char)in[i+k]&63);i+=n;o.push_back(char16_t(cp));}return o;}
static std::string u8(const uint16_t* p,size_t n){std::string o;for(size_t i=0;i<n;i++){unsigned c=p[i];if(c<0x80)o+=char(c);else if(c<0x800){o+=char(0xC0|c>>6);o+=char(0x80|(c&63));}else{o+=char(0xE0|c>>12);o+=char(0x80|((c>>6)&63));o+=char(0x80|(c&63));}}return o;}
int main(int argc,char**argv){
  void*h=s9_open(argv[1],argv[2],2); if(!h){fprintf(stderr,"open failed\n");return 2;}
  std::string line;
  std::vector<int32_t> ends(256),lens(256); std::vector<uint16_t> text(1<<14); std::vector<double> sm(256);
  while(std::getline(std::cin,line)){
    if(line.empty())continue;
    size_t t1=line.find('\t'),t2=line.find('\t',t1+1);
    std::string id=line.substr(0,t1),ctx=line.substr(t1+1,t2-t1-1),kana=line.substr(t2+1);
    auto c=u16(ctx),k=u16(kana); double margin=0;
    int n=s9_mark_spans(h,(const uint16_t*)c.data(),(int)c.size(),(const uint16_t*)k.data(),(int)k.size(),64,ends.data(),lens.data(),256,text.data(),(int)text.size(),&margin,sm.data());
    std::string top,spans; size_t off=0;
    for(int i=0;i<n;i++){std::string w=u8(text.data()+off,lens[i]);off+=lens[i];top+=w;if(i)spans+="/";spans+=w+":"+std::to_string((long long)sm[i]);}
    printf("%s\t%s\t%.1f\t%s\n",id.c_str(),top.c_str(),margin,spans.c_str());
    fflush(stdout);
  }
  return 0;
}
