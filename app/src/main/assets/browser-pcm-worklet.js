const framesPerPacket = 1024;
const packetSize = 4 + framesPerPacket * 8;

class BrowserPcmProcessor extends AudioWorkletProcessor {
    constructor() {
        super();
        this.free = Array.from({length: 4}, () => new DataView(new ArrayBuffer(packetSize)));
        this.used = 0;
        this.packet = null;
        this.port.onmessage = ({data}) => this.free.push(new DataView(data));
    }

    process(inputs) {
        // Keep the graph clocked. The output is always silent.
        const [left, right = left] = inputs[0];
        if (!left) return true;
        for (let i = 0; i < left.length; i++) {
            this.packet ??= this.free.pop();
            if (!this.packet) break;
            const offset = 4 + this.used * 8;
            this.packet.setFloat32(offset, left[i], true);
            this.packet.setFloat32(offset + 4, right[i], true);
            if (++this.used === framesPerPacket) {
                this.packet.setUint32(0, sampleRate, true);
                const buffer = this.packet.buffer;
                this.packet = null;
                this.used = 0;
                this.port.postMessage(buffer, [buffer]);
            }
        }
        return true;
    }
}

registerProcessor('arsonplay-browser-pcm', BrowserPcmProcessor);
