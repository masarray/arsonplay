// Qualification only: four fixed transferable buffers, no unbounded queue.
// Track dropped frames explicitly rather than accepting discontinuous PCM.
const packetFrames=2048;
function slot(buffer) {
  return {buffer, header:new Int32Array(buffer,0,3), pcm:new Float32Array(buffer,12)};
}
class MixerBridge extends AudioWorkletProcessor {
  constructor() {
    super();
    this.free=[];
    for(let i=0;i<4;i++)this.free.push(slot(new ArrayBuffer(12+packetFrames*8)));
    this.active=this.free.pop();
    this.used=0;
    this.lost=0;
    this.seq=0;
    this.port.onmessage=({data})=>{this.free.push(slot(data));};
  }
  process(inputs,outputs) {
    for(const channel of outputs[0])channel.fill(0);
    const input=inputs[0];
    if(!input.length)return true;
    const l=input[0],r=input[1]||l;
    let offset=0;
    while(offset<l.length){
      if(!this.active){
        this.active=this.free.pop();
        if(!this.active){this.lost+=l.length-offset;break;}
      }
      const n=Math.min(l.length-offset,packetFrames-this.used);
      const pcm=this.active.pcm;
      for(let i=0;i<n;i++){
        pcm[(this.used+i)*2]=l[offset+i];
        pcm[(this.used+i)*2+1]=r[offset+i];
      }
      this.used+=n;offset+=n;
      if(this.used===packetFrames){
        const a=this.active;
        a.header[0]=sampleRate;a.header[1]=this.seq++;a.header[2]=this.lost;
        this.active=null;this.used=0;
        this.port.postMessage(a.buffer,[a.buffer]);
      }
    }
    return true;
  }
}
registerProcessor('mixer-bridge',MixerBridge);
