(() => {
    const player = document.getElementById('tone');
    const button = document.getElementById('test');
    const status = document.getElementById('status');

    function stereoTone() {
        const rate = 48000;
        const section = rate * 3 / 4;
        const frames = 3 * section;
        const bytes = new ArrayBuffer(44 + frames * 4);
        const data = new DataView(bytes);
        const label = (offset, value) => {
            for (let i = 0; i < value.length; i++) data.setUint8(offset + i, value.charCodeAt(i));
        };
        label(0, 'RIFF');
        data.setUint32(4, bytes.byteLength - 8, true);
        label(8, 'WAVEfmt ');
        data.setUint32(16, 16, true);
        data.setUint16(20, 1, true);
        data.setUint16(22, 2, true);
        data.setUint32(24, rate, true);
        data.setUint32(28, rate * 4, true);
        data.setUint16(32, 4, true);
        data.setUint16(34, 16, true);
        label(36, 'data');
        data.setUint32(40, frames * 4, true);

        // −24 dBFS peak per channel, with 15 ms edges.
        const peak = Math.round(32767 * Math.pow(10, -24 / 20));
        const fade = Math.round(rate * .015);
        for (let i = 0; i < frames; i++) {
            const part = Math.floor(i / section);
            const t = i % section;
            const envelope = Math.min(1, t / fade, (section - t - 1) / fade);
            const left = part === 1 ? 0 : Math.round(peak * envelope * Math.sin(2 * Math.PI * 440 * t / rate));
            const right = part === 0 ? 0 : Math.round(peak * envelope * Math.sin(2 * Math.PI * 660 * t / rate));
            data.setInt16(44 + i * 4, left, true);
            data.setInt16(46 + i * 4, right, true);
        }
        return new Blob([bytes], {type: 'audio/wav'});
    }

    button.addEventListener('click', async () => {
        if (!player.paused) {
            player.pause();
            return;
        }
        try {
            player.src ||= URL.createObjectURL(stereoTone());
            await player.play();
        } catch (_) {
            status.textContent = 'The test tone could not start in this WebView.';
        }
    });
    player.addEventListener('playing', () => {
        button.textContent = 'Stop stereo test';
        status.textContent = 'Tone playing. Check the mixer meters for signal.';
    });
    player.addEventListener('pause', () => {
        button.textContent = 'Play stereo test';
        status.textContent = 'Tone stopped.';
    });
})();
