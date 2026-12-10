"use strict";const a=require("node:assert/strict"),{bankCount}=require("./layout-policy.js");a.equal(bankCount(757,102,6,12),7);a.equal(bankCount(592,102,6,12),5);a.equal(bankCount(524,102,6,12),4);a.equal(bankCount(244,102,6,12),2);a.equal(bankCount(210,102,6,12),2);a.equal(bankCount(209,102,6,12),1);a.equal(bankCount(0,102,6,12),1);a.equal(bankCount(5000,102,6,12),12);console.log("stereo bank layout PASS");
const {position,valueAt}=require("./layout-policy.js");for(const [v,p] of [[10,0],[0,.23],[-12,.46],[-24,.61],[-36,.73],[-48,.86],[-60,1]])a.ok(Math.abs(position(v)-p)<1e-9);for(const kind of ["mix","gain","player"])for(let p=0;p<=1;p+=.05)a.ok(Math.abs(position(valueAt(p,kind),kind)-p)<1e-9);a.equal(position(70,"player"),.3);a.equal(valueAt(0,"player"),100);a.equal(valueAt(1,"player"),0);console.log("fader calibration PASS");

// MAIN-sized instrument geometry, using the actual CSS border-box width.
const strip=116,gap=6,master=strip,side=145;
for(const [viewport,sidebar,expected] of [[873,0,6],[873,side,5],[800,0,5],[800,side,4],[740,0,5],[740,side,3],[568,0,3],[568,side,2],[320,80,1],[320,0,1],[1024,0,7],[1024,side,6]]){const available=viewport-master-sidebar,n=bankCount(available,strip,gap,12);a.equal(n,expected);a.ok(n*strip+(n-1)*gap<=available)}
const meterX=4,meterW=60,instrumentWidth=strip-1-4-3,faderW=instrumentWidth-meterW,center=meterX+meterW+faderW/2-3,pocketW=32,capW=27;
a.equal(faderW,48);a.equal(center,85);a.equal(center-pocketW/2-(meterX+meterW),5);a.ok(center-capW/2>meterX+meterW);a.ok(center+capW/2<strip);
console.log("MAIN-width responsive banking and instrument separation PASS");
