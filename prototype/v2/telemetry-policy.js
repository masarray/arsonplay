/* Bounded display telemetry; no dependency, no audio callback work. Demo source is explicit. */
(function(root){"use strict";
const BINS=96,HISTORY=180,GR_HZ=30,RTA_HZ=20;
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v));
const smooth=(previous,target,dt,tau)=>previous+(target-previous)*(-Math.expm1(-Math.max(0,dt)/Math.max(1,tau)));
const reduction=(db,threshold,ratio)=>Math.max(0,db-threshold)*(1-1/Math.max(1,ratio));
const playerPercent=db=>db<=-60?0:Math.round(clamp(100*Math.pow(10,db/20),0,100));
class History{constructor(){this.gr=new Float32Array(HISTORY);this.input=new Float32Array(HISTORY).fill(-84);this.output=new Float32Array(HISTORY).fill(-84);this.head=0;this.current=0}push(db,dt,p){const target=reduction(db,p.threshold,p.ratio);this.current=smooth(this.current,target,dt,target>this.current?p.attack:p.release);this.gr[this.head]=this.current;this.input[this.head]=db;this.output[this.head]=clamp(db-this.current+p.makeup,-84,0);this.head=(this.head+1)%HISTORY}at(array,index){return array[(this.head+index)%HISTORY]}}
class Spectrum{constructor(){this.values=new Float32Array(BINS).fill(-84);this.scratch=new Float32Array(BINS);this.freq=Float32Array.from({length:BINS},(_,i)=>20*Math.pow(1000,i/(BINS-1)))}update(values,dt){for(let i=0;i<BINS;i++){const x=Number.isFinite(values[i])?clamp(values[i],-84,0):-84;this.scratch[i]=x}for(let i=0;i<BINS;i++){const x=(this.scratch[Math.max(0,i-2)]+2*this.scratch[Math.max(0,i-1)]+3*this.scratch[i]+2*this.scratch[Math.min(BINS-1,i+1)]+this.scratch[Math.min(BINS-1,i+2)])/9;this.values[i]=smooth(this.values[i],x,dt,x>this.values[i]?45:260)}}}
function eqDb(f,bands,sr=48000){let db=0;const w=2*Math.PI*f/sr,cr=Math.cos(w),ci=-Math.sin(w),c2=Math.cos(2*w),s2=-Math.sin(2*w);for(const b of bands){const A=Math.pow(10,b.g/40),w0=2*Math.PI*b.f/sr,alpha=Math.sin(w0)/(2*b.q),a1=-2*Math.cos(w0),a0=1+alpha/A,a2=1-alpha/A,b0=1+alpha*A,b2=1-alpha*A;db+=10*Math.log10(((b0+a1*cr+b2*c2)**2+(a1*ci+b2*s2)**2)/((a0+a1*cr+a2*c2)**2+(a1*ci+a2*s2)**2))}return db}
const demoLevel=t=>Math.min(0,-42+29*Math.pow(Math.max(0,Math.sin(t*4.3)+.28*Math.sin(t*10.7)),1.1));
function demoSpectrum(f,i,t){return clamp(-66+25*Math.exp(-Math.pow(Math.log2(f/180)/1.7,2)/2)+14*Math.exp(-Math.pow(Math.log2(f/2200)/1.6,2)/2)+3*Math.sin(i*1.18+t*3.3)+1.5*Math.sin(i*2.3-t*1.8)+4*Math.sin(t*2.1+i*.1),-84,0)}
const api={BINS,HISTORY,GR_HZ,RTA_HZ,clamp,smooth,reduction,playerPercent,History,Spectrum,eqDb,demoLevel,demoSpectrum};if(typeof module!=="undefined"&&module.exports)module.exports=api;else root.ArSonTelemetry=api;
})(typeof globalThis!=="undefined"?globalThis:this);
