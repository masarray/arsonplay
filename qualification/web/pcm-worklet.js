// Qualification only. One transferable block is reused; no queue grows on
// the render thread. A busy consumer misses samples instead of delaying audio.
class MixerBridge extends AudioWorkletProcessor {
  constructor() {
    super();
    this.buffer = new ArrayBuffer(4+2048*2*4);
    this.header = new Int32Array(this.buffer,0,1);
    this.header[0] = sampleRate;
    this.pcm = new Float32Array(this.buffer,4);
    this.used = 0;
    this.port.onmessage = ({data}) => {
      this.buffer=data;
      this.pcm=new Float32Array(data,4);
      this.used=0;
    };
  }
  process(inputs, outputs) {
    for (const channel of outputs[0]) channel.fill(0);
    const input=inputs[0];
    if (!this.buffer || !input.length) return true;
    const left=input[0], right=input[1] || left;
    const take=Math.min(left.length,2048-this.used);
    for(let i=0;i<take;i++){
      this.pcm[(this.used+i)*2]=left[i];
      this.pcm[(this.used+i)*2+1]=right[i];
    }
    this.used+=take;
    if(this.used===2048){
      const block=this.buffer;
      this.buffer=null; this.pcm=null; this.header=null;
      this.port.postMessage(block,[block]);
    }
    return true;
  }
}
registerProcessor('mixer-bridge',MixerBridge);
