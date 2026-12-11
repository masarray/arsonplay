(() => {
    if (window !== window.top || !window.ArSonPlayPcm || !window.AudioWorkletNode) return;

    const bridge = window.ArSonPlayPcm;
    let enabled = false;
    let current = null;
    let context = null;
    let module = null;
    // Four worklet buffers per capture. Acknowledge each to its original worklet
    // even when navigation or seeking has already replaced that graph.
    const replies = [];

    bridge.onmessage = ({data}) => {
        if (data !== 'ack') return;
        const reply = replies.shift();
        if (reply && reply.capture === current) reply.capture.node.port.postMessage(reply.buffer, [reply.buffer]);
    };

    function stop() {
        const capture = current;
        if (!capture) return;
        current = null;
        capture.source?.disconnect();
        capture.node?.disconnect();
        capture.node?.port.close();
        capture.stream?.getTracks().forEach(track => track.stop());
        bridge.postMessage('idle');
    }

    async function start(media) {
        if (!enabled || !(media instanceof HTMLVideoElement) || media.paused ||
            media.seeking || media.ended || media.mediaKeys || media.srcObject ||
            !media.currentSrc || typeof media.captureStream !== 'function' || current?.media === media) return;

        stop();
        const capture = {media};
        current = capture;
        try {
            context ??= new AudioContext({latencyHint: 'interactive'});
            const resumed = context.resume();
            module ??= context.audioWorklet.addModule('/.arsonplay/browser-pcm-worklet.js');
            await Promise.all([resumed, module]);
            if (current !== capture) return;

            // Let the browser enforce origin and encrypted-media restrictions.
            // The element keeps its original playback path during the PCM probe.
            capture.stream = media.captureStream();
            capture.stream.getVideoTracks().forEach(track => track.stop());
            if (!capture.stream.getAudioTracks().length) {
                // Chromium may publish tracks asynchronously after captureStream().
                await new Promise(resolve => {
                    const trackAdded = () => {
                        if (!capture.stream.getAudioTracks().length) return;
                        clearTimeout(timeout);
                        capture.stream.removeEventListener('addtrack', trackAdded);
                        resolve();
                    };
                    const timeout = setTimeout(() => {
                        capture.stream.removeEventListener('addtrack', trackAdded);
                        resolve();
                    }, 750);
                    capture.stream.addEventListener('addtrack', trackAdded);
                });
                if (current !== capture) return;
                if (!capture.stream.getAudioTracks().length) { stop(); return; }
            }
            capture.stream.addEventListener('removetrack', () => {
                if (current === capture) stop();
            });
            capture.source = context.createMediaStreamSource(capture.stream);
            const node = new AudioWorkletNode(context, 'arsonplay-browser-pcm', {
                numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [1]
            });
            capture.node = node;
            node.port.onmessage = ({data}) => {
                if (current !== capture) return;
                if (replies.length >= 4) {
                    node.port.postMessage(data, [data]);
                    return;
                }
                replies.push({capture, buffer: data});
                bridge.postMessage(data);
            };
            node.onprocessorerror = () => { if (current === capture) stop(); };
            capture.source.connect(node).connect(context.destination);
        } catch (_) {
            if (current === capture) stop();
        }
    }

    for (const event of ['playing', 'seeked']) {
        document.addEventListener(event, e => { void start(e.target); }, true);
    }
    for (const event of ['pause', 'seeking', 'ended', 'emptied', 'encrypted']) {
        document.addEventListener(event, e => { if (current?.media === e.target) stop(); }, true);
    }
    // Resume Web Audio inside the real user gesture where required by WebView.
    document.addEventListener('pointerdown', e => {
        if (enabled && e.isTrusted) {
            context ??= new AudioContext({latencyHint: 'interactive'});
            context.resume().catch(() => {});
        }
    }, true);
    window.addEventListener('pagehide', stop);
    window.ArSonPlaySetPcmEnabled = on => {
        enabled = on;
        if (on) {
            const video = [...document.querySelectorAll('video')].find(element => !element.paused);
            if (video) void start(video);
        } else {
            stop();
            if (context?.state === 'running') context.suspend().catch(() => {});
        }
    };
})();
