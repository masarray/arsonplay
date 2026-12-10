"use strict";
(function(root){function bankCount(width,strip,gap,total){if(!Number.isFinite(width)||!Number.isFinite(strip)||strip<=0||!Number.isFinite(gap)||gap<0||!Number.isInteger(total)||total<=0)return 0;return Math.max(1,Math.min(total,Math.floor((Math.max(0,width)+gap)/(strip+gap))))}const dbCurve=[[10,0],[0,.23],[-12,.46],[-24,.61],[-36,.73],[-48,.86],[-60,1]];
function curveFor(kind){return kind==="gain"?[[24,0],[-24,1]]:kind==="player"?[[100,0],[0,1]]:dbCurve}
function position(value,kind="mix"){const c=curveFor(kind);if(value>=c[0][0])return 0;if(value<=c[c.length-1][0])return 1;for(let i=1;i<c.length;i++){const [a,x]=c[i-1],[b,y]=c[i];if(value>=b)return x+(a-value)/(a-b)*(y-x)}return 1}
function valueAt(p,kind="mix"){const c=curveFor(kind);p=Math.min(1,Math.max(0,p));for(let i=1;i<c.length;i++){const [a,x]=c[i-1],[b,y]=c[i];if(p<=y)return a+(b-a)*(p-x)/(y-x)}return c[c.length-1][0]}
const api={bankCount,position,valueAt};if(typeof module!=="undefined"&&module.exports)module.exports=api;else root.ArSonLayout=api})(typeof globalThis!=="undefined"?globalThis:this);
