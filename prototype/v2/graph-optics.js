/* Shared graph optical feedback. Finite state and cached glow sprites; UI only. */
(function(root){"use strict";
const HIT_RADIUS=24,TAU_IN=45,TAU_OUT=85;
function focus(keys,initial,reduced=false){
  const levels=new Map(keys.map(k=>[k,k===initial?.64:0]));let selected=initial,hovered=null,pressed=null,last=null;
  const valid=k=>levels.has(k);
  const goal=k=>k===pressed?1:k===hovered?.83:k===selected?.64:0;
  return {select(k){if(valid(k))selected=k},hover(k){hovered=valid(k)?k:null},press(k){if(valid(k)){selected=k;pressed=k}},release(){pressed=null},clearHover(){hovered=null},
    level(k){return levels.get(k)||0},active(k){return k===pressed},
    step(now){const dt=last===null?16:Math.max(0,Math.min(48,now-last));last=now;let changed=false;for(const [k,v] of levels){const t=goal(k),next=reduced||Math.abs(t-v)<.004?t:v+(t-v)*(-Math.expm1(-dt/(t>v?TAU_IN:TAU_OUT)));if(next!==v){levels.set(k,next);changed=true}}return changed}
  }
}
function nearest(handles,x,y,radius=HIT_RADIUS){let result=null,best=radius*radius;for(const h of handles){const ds=(h.x-x)**2+(h.y-y)**2;if(ds<=best){if(!result||ds<best){result=h;best=ds}}}return result}
function ramp(c,y0,y1,stops){const p=c.createLinearGradient(0,y0,0,y1===y0?y0+.01:y1);for(const [v,h] of stops)p.addColorStop(v,h);return p}
// Only seven possible graph colors; each sprite built once, never per frame.
const colors=new Set(["#76c4a0","#df847e","#aa9ad3","#e9ae56","#79cfe2","#83c9a2"]),sprites=new Map();
function sprite(color){if(!colors.has(color))color="#79cfe2";if(sprites.has(color))return sprites.get(color);const a=document.createElement("canvas");a.width=a.height=112;const c=a.getContext("2d"),p=c.createRadialGradient(56,56,0,56,56,56);p.addColorStop(0,color+"70");p.addColorStop(.46,color+"52");p.addColorStop(.72,color+"30");p.addColorStop(.88,color+"10");p.addColorStop(1,color+"00");c.fillStyle=p;c.fillRect(0,0,112,112);sprites.set(color,a);return a}
function handle(c,a,level=0){
  const r=19+9*level,core=10+level*.7;
  c.save();c.globalAlpha=.43+.57*level;c.drawImage(sprite(a.color),a.x-r,a.y-r,r*2,r*2);c.globalAlpha=1;
  c.beginPath();c.arc(a.x,a.y,r-4,0,Math.PI*2);c.strokeStyle=a.color;c.globalAlpha=.32+.6*level;c.lineWidth=.85+.8*level;c.stroke();c.globalAlpha=1;
  c.beginPath();c.arc(a.x,a.y,core,0,Math.PI*2);c.fillStyle=a.color;c.fill();c.strokeStyle="#e7faf6";c.globalAlpha=.72+.25*level;c.lineWidth=.8+.5*level;c.stroke();c.globalAlpha=1;
  c.fillStyle="#142229";c.font="bold 10px Inter,sans-serif";c.textAlign="center";c.textBaseline="middle";c.fillText(a.label,a.x,a.y+.3);c.restore();
}
const api={HIT_RADIUS,focus,nearest,ramp,handle};if(typeof module!=="undefined"&&module.exports)module.exports=api;else root.ArSonGraphOptics=api;
})(typeof globalThis!=="undefined"?globalThis:this);
