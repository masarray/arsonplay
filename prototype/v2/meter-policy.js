/* SPDX-License-Identifier: AGPL-3.0-only
 * Adapted from ArSonMix src/MixerLedMeterPolicy.h at 3cf6637cca2e833438b9c1f018f767e1ac8bbb37.
 * Display-only V51 contract; no PCM processing. */
(function(root){
"use strict";
// Compact mobile optics: original V51 geometry scaled ~0.85; same calibrated steps/hold policy.
const PITCH=12,CELL=10,HOLD=850,RELEASE=120;
const steps=(db,rows)=>rows<=0||!Number.isFinite(db)?0:Math.max(0,Math.min(rows,Math.round(Math.max(0,Math.min(1,(db+60)/60))*rows)));
class LaneState{
 constructor(){this.lit=0;this.peak=0;this.holdUntil=0;this.lastRelease=0;this.peakDb=-120;this.lastDb=-120;this.lastFrame=-1}
 observe(fresh,db,now,rows){if(fresh){this.lastDb=Number.isFinite(db)?db:-120;this.lastFrame=now}return this.update(this.lastFrame>=0&&now-this.lastFrame<=100?this.lastDb:-120,now,rows)}
 update(db,now,rows){const a=this.lit,b=this.peak,c=this.peakDb;this.lit=steps(db,rows);if(this.lit>this.peak){this.peak=this.lit;this.holdUntil=now+HOLD;this.lastRelease=now;this.peakDb=db}else if(now>this.holdUntil&&now-this.lastRelease>=RELEASE){const elapsed=Math.min(rows,Math.floor((now-Math.max(this.holdUntil,this.lastRelease))/RELEASE));if(elapsed>0){this.peak=Math.max(this.lit,this.peak-elapsed);this.lastRelease=now;this.peakDb=this.peak===this.lit&&this.lit>0?db:this.peak>0?-60+60*this.peak/rows:-120}}
 if(this.peak===this.lit&&this.lit>0&&Number.isFinite(db))this.peakDb=Math.max(this.peakDb,db);if(this.peak===0)this.peakDb=-120;return a!==this.lit||b!==this.peak||c!==this.peakDb}
 markerRow(rows){return this.peak>0&&rows>0?Math.min(rows-1,this.peak):-1}
}
const api={PITCH,CELL,HOLD,RELEASE,steps,LaneState};
if(typeof module!=="undefined"&&module.exports)module.exports=api;else root.ArSonMeter=api;
})(typeof globalThis!=="undefined"?globalThis:this);
