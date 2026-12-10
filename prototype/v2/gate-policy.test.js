"use strict";const a=require("node:assert/strict"),P=require("./gate-policy.js"),h=new P.History(),p=P.defaults();
const near=(a1,b,e=.001)=>a.ok(Math.abs(a1-b)<e);
a.equal(P.N,100);a.equal(P.HZ,20);a.equal(P.height(-100),0);a.equal(P.height(-Infinity),0);near(P.height(-95),.05);
a.equal(P.expansionDb(-64,p),16);a.equal(P.expansionDb(-56,p),3);a.equal(P.expansionDb(-20,p),0);a.equal(P.expansionDb(-90,p),31);a.equal(P.transfer(-64,p),-80);
let previous=P.expansionDb(-100,p);for(let i=1;i<=10000;i++){const v=P.expansionDb(-100+i*.01,p);a.ok(v<=previous+.0001&&Math.abs(v-previous)<.021);previous=v}
for(let i=0;i<100;i++)h.demo(-64,50,p);a.ok(h.reducing);near(h.latest,-80,.01);a.ok(P.height(h.latest)<P.height(-64));a.equal(h.count,100);a.equal(h.pre.length,100);
h.demo(-20,50,p);a.ok(h.atten<3);for(let i=0;i<10;i++)h.demo(-20,50,p);near(h.latest,-20,.01);h.demo(-64,20,p);a.ok(h.hold>0);h.demo(-64,20,p);a.ok(h.reducing&&h.atten>0&&h.atten<16);
a.equal(P.expansionDb(-90,{...p,ratio:1}),0);a.equal(P.expansionDb(-90,{...p,depth:0}),0);
h.reset();a.equal(h.count,0);a.ok(Number.isNaN(h.latest));a.equal(h.push(NaN,-95),false);for(let i=0;i<125;i++)h.push(-60,-90+i/10);a.equal(h.head,25);near(h.at(h.post,99),-77.6);near(h.at(h.post,0),-87.5);
console.log("expander knee, ratio, range, hold, attack/release and history PASS");
