"use strict";
const assert=require("node:assert/strict");
const {steps,LaneState}=require("./meter-policy.js");
assert.equal(steps(-60,19),0);assert.equal(steps(0,19),19);assert.equal(steps(-30,19),10);assert.equal(steps(NaN,19),0);assert.equal(steps(12,19),19);assert.equal(steps(-120,19),0);assert.equal(steps(-12,0),0);
for(let i=-120;i<=12;i++)assert.ok(steps(i,19)<=steps(i+1,19));
const s=new LaneState();s.observe(true,0,0,20);assert.equal(s.lit,20);assert.equal(s.peak,20);s.observe(false,0,101,20);assert.equal(s.lit,0);assert.equal(s.peak,20);s.observe(true,-60,970,20);assert.equal(s.peak,19);assert.equal(s.markerRow(20),19);s.observe(true,-60,1090,20);assert.equal(s.peak,18);s.observe(true,-60,5000,20);assert.equal(s.peak,0);assert.equal(s.markerRow(20),-1);
console.log("V51 meter policy: PASS");
