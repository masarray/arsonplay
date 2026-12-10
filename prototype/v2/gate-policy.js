/* Gate display: bounded 5-second log-peak history, independent of audio processing. */
(function(root){"use strict";
const N=100,HZ=20,STEP=1000/HZ,FLOOR=-100;
const clamp=(x,a,b)=>Math.max(a,Math.min(b,x));
const defaults=()=>({threshold:-56,depth:31,ratio:3,knee:12,attack:18,release:470,hold:40});
const height=db=>Number.isFinite(db)?clamp((db-FLOOR)/-FLOOR,0,1):0;
// Same continuous static gain law as native/dsp/DownwardExpander.h.
function expansionDb(db,p){const d=p.threshold-db,k=p.knee,half=k*.5;const shaped=k>0&&d>-half&&d<half?(d+half)**2/(2*k):Math.max(0,d);return clamp((p.ratio-1)*shaped,0,p.depth)}
const transfer=(db,p)=>db-expansionDb(db,p);
function demoPeak(t){const phase=((t%5)+5)%5,i=t*20,voice=(phase>.35&&phase<1.55)||(phase>2&&phase<3.35);return voice?-27+10*Math.sin(i*.78)+5*Math.sin(i*1.71):-64+2*Math.sin(i*1.4)}
class History{
constructor(){this.pre=new Float32Array(N);this.post=new Float32Array(N);this.reset()}
reset(){this.pre.fill(FLOOR);this.post.fill(FLOOR);this.head=0;this.count=0;this.atten=0;this.hold=0;this.reducing=false;this.latest=NaN}
push(pre,post){if(!Number.isFinite(pre)||!Number.isFinite(post))return false;this.pre[this.head]=clamp(pre,FLOOR,0);this.post[this.head]=clamp(post,FLOOR,0);this.head=(this.head+1)%N;this.count=Math.min(N,this.count+1);this.latest=post;return true}
at(a,i){return a[(this.head+i)%N]}
demo(pre,dt,p){dt=clamp(dt,0,100);if(pre>=p.threshold+p.knee*.5)this.hold=p.hold;else this.hold=Math.max(0,this.hold-dt);const target=this.hold>0?0:expansionDb(pre,p),tau=target<this.atten?p.attack:p.release;this.atten+=(target-this.atten)*(-Math.expm1(-dt/Math.max(1,tau)));this.reducing=this.atten>.1;this.push(pre,pre-this.atten)}
}
const api={N,HZ,STEP,FLOOR,defaults,height,expansionDb,transfer,demoPeak,History};if(typeof module!=="undefined"&&module.exports)module.exports=api;else root.ArSonGatePolicy=api;
})(typeof globalThis!=="undefined"?globalThis:this);
