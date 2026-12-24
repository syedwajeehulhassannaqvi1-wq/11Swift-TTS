package com.wajeeh.swifttts;
import java.util.*;
public class Fuzz { public static void main(String[] a) {
  ScriptRouter.setSymbolFix(true);
  long b0=System.nanoTime(); int n=UrduWords.warmUp(); System.out.printf("library build (cold): %.1f ms for %d words%n",(System.nanoTime()-b0)/1e6,n);
  String pool="دلتمکہہھیےںٹڈڑپچگژاآبسعمنرقفوءئؤةكيىه ،۔.!؟ \n12٣\u064E\u064F\u0650\u0651\u0652\u064B\u0670\u06D6";
  Random r=new Random(42); int bad=0;
  for(int it=0;it<200000;it++){
    int len=1+r.nextInt(40); StringBuilder sb=new StringBuilder();
    for(int i=0;i<len;i++) sb.append(pool.charAt(r.nextInt(pool.length())));
    String s=sb.toString();
    for(boolean d:new boolean[]{false,true}){
      try{
        StringBuilder out=new StringBuilder();
        for(ScriptRouter.Piece p:ScriptRouter.splitWords(s,d)) out.append(p.text);
        if(!out.toString().equals(s)){bad++; if(bad<4) System.out.println("MISMATCH: "+s);}
      }catch(Throwable t){bad++; System.out.println("EXC "+t+" on "+s);}
    }
  }
  // the salawat sign is replaced by its spelling and must never reach the engine as a sign
  for(boolean d:new boolean[]{false,true}) for(String x:new String[]{"ﷺ","حضورﷺ","ﷺکا","قال ﷺ۔","a ﷺ b"}){
    StringBuilder o=new StringBuilder(); for(ScriptRouter.Piece p:ScriptRouter.splitWords(x,d)) o.append(p.text);
    if(o.indexOf("\uFDFA")>=0||o.length()<x.length()){bad++; System.out.println("SALAWAT problem: "+x+" -> "+o);} }
  System.out.println("fuzz problems: "+bad);
  if(bad>0) System.exit(1);
  // segment() end to end
  String s="میرا دِل بہت دُکھی ہے۔ بِسْمِ اللَّهِ الرَّحْمَنِ الرَّحِيمِ۔ Hello 123";
  for(ScriptRouter.Run r2: ScriptRouter.segment(s,true,true,"ur")) System.out.println(r2.lang.code+" : "+r2.text);
}}
