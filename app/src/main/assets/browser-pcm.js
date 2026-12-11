(() => {
    if (window !== window.top || !window.ArSonPlayPcm) return;

    const bridge = window.ArSonPlayPcm;
    let enabled = false;
    let diagnostics = false;
    const trace = message => { if (diagnostics) console.debug('ArSonPlay PCM: ' + message); };
    let current = null;
    let context = null;
    let module = null;
    let scanTimer = null;
    let previousAttempt = null;
    let lastStatus = '';
    function report(status) {
        if (status === lastStatus) return;
        lastStatus = status;
        bridge.postMessage(status);
    }
    // Four credits per capture. A late acknowledgement cannot recycle a
    // buffer into a different media element's graph.
    const replies = [];

    bridge.onmessage = ({data}) => {
        if (data === 'enable' || data === 'disable') {
            window.ArSonPlaySetPcmEnabled(data === 'enable');
            return;
        }
        if (data !== 'ack') return;
        const reply = replies.shift();
        if (reply && reply.capture === current) reply.capture.recycle(reply.buffer);
    };

    function send(capture, buffer) {
        if (current !== capture) return;
        if (replies.length >= 4) {
            capture.recycle(buffer);
            return;
        }
        if (!capture.hasSignal) {
            const samples = new DataView(buffer);
            for (let offset = 4; offset < samples.byteLength; offset += 4) {
                if (Math.abs(samples.getFloat32(offset, true)) > 0.0001) {
                    capture.hasSignal = true;
                    break;
                }
            }
            if (!capture.hasSignal && performance.now() - capture.started > 1500) report('no-signal');
        }
        replies.push({capture, buffer});
        bridge.postMessage(buffer);
    }

    function connect(capture, worklet) {
        let node;
        trace(worklet ? "AudioWorklet" : "ScriptProcessor");
        if (worklet) {
            node = new AudioWorkletNode(context, 'arsonplay-browser-pcm', {
                numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [1]
            });
            capture.recycle = buffer => node.port.postMessage(buffer, [buffer]);
            node.port.onmessage = ({data}) => send(capture, data);
            node.onprocessorerror = () => { if (current === capture) stop(); };
        } else {
            // Some pages forbid fetching a worklet module. This built-in
            // Web Audio node can still process the track permitted by WebView.
            const frames = 1024;
            const free = Array.from({length: 4}, () => new ArrayBuffer(4 + frames * 8));
            node = context.createScriptProcessor(frames, 2, 1);
            capture.recycle = buffer => free.push(buffer);
            node.onaudioprocess = event => {
                event.outputBuffer.getChannelData(0).fill(0);
                if (current !== capture || !free.length) return;
                const buffer = free.pop();
                const data = new DataView(buffer);
                const left = event.inputBuffer.getChannelData(0);
                const right = event.inputBuffer.getChannelData(1);
                data.setUint32(0, context.sampleRate, true);
                for (let frame = 0; frame < frames; frame++) {
                    const offset = 4 + frame * 8;
                    data.setFloat32(offset, left[frame], true);
                    data.setFloat32(offset + 4, right[frame], true);
                }
                send(capture, buffer);
            };
        }
        capture.node = node;
        capture.source.connect(node).connect(context.destination);
    }

    function stop() {
        const capture = current;
        if (!capture) return;
        current = null;
        capture.source?.disconnect();
        capture.node?.disconnect();
        capture.node?.port?.close();
        capture.stream?.getTracks().forEach(track => track.stop());
        lastStatus = '';
        bridge.postMessage('idle');
    }

    async function start(media) {
        if (!enabled || !media?.isConnected || media.paused || media.seeking || media.ended ||
            media.readyState < HTMLMediaElement.HAVE_CURRENT_DATA || !media.currentSrc) return;
        const src = media.currentSrc;
        if (current?.media === media && current.src === src) return;
        if (previousAttempt?.media === media && previousAttempt.src === src &&
            performance.now() - previousAttempt.time < 4000) return;

        stop();
        previousAttempt = {media, src, time: performance.now()};
        if (media.mediaKeys || media.srcObject) { report('restricted'); return; }
        if (!window.AudioContext || typeof media.captureStream !== 'function') {
            report('unsupported');
            return;
        }
        report('probing');
        const capture = {media, src, started: performance.now(), hasSignal: false};
        current = capture;
        try {
            context ??= new AudioContext({latencyHint: 'interactive'});
            if (context.state === 'suspended') report('resume');
            const resumed = context.resume();
            module ??= context.audioWorklet?.addModule('/.arsonplay/browser-pcm-worklet.js')
                .then(() => true, () => false) ?? Promise.resolve(false);
            const [, worklet] = await Promise.all([resumed, module]);
            if (current !== capture) return;
            trace(`context=${context.state} rate=${context.sampleRate}`);

            // Let the browser enforce origin and encrypted-media restrictions.
            // The element keeps its original playback path during the PCM probe.
            capture.stream = media.captureStream();
            trace(`captured audioTracks=${capture.stream.getAudioTracks().length}`);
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
                if (!capture.stream.getAudioTracks().length) { stop(); report('no-track'); return; }
            }
            capture.stream.addEventListener('removetrack', () => {
                if (current === capture) stop();
            });
            trace(`audioMuted=${capture.stream.getAudioTracks()[0].muted}`);
            report('probing');
            capture.started = performance.now();
            capture.source = context.createMediaStreamSource(capture.stream);
            connect(capture, worklet);
        } catch (error) {
            trace(`capture failed: ${error.name}: ${error.message}`);
            if (current === capture) {
                stop();
                report(error.name === 'SecurityError' || error.name === 'NotSupportedError' ? 'restricted' : 'no-track');
            }
        }
    }

    function scan() {
        if (!enabled) return;
        if (current?.media.isConnected && !current.media.paused && current.media.currentSrc === current.src) return;
        if (current) stop();
        const media = [...document.querySelectorAll('video, audio')].find(element => !element.paused && !element.ended);
        if (media) void start(media);
        else report('awaiting-play');
    }

    for (const event of ['playing', 'seeked', 'canplay']) {
        document.addEventListener(event, e => {
            if (e.target instanceof HTMLMediaElement) {
                if (event !== 'canplay') previousAttempt = null;
                void start(e.target);
            }
        }, true);
    }
    for (const event of ['pause', 'seeking', 'ended', 'emptied', 'encrypted']) {
        document.addEventListener(event, e => { if (current?.media === e.target) stop(); }, true);
    }
    // Resume Web Audio inside the real user gesture where required by WebView.
    document.addEventListener('click', e => {
        if (enabled && e.isTrusted && window.AudioContext) {
            context ??= new AudioContext({latencyHint: 'interactive'});
            context.resume().catch(() => {});
        }
    }, true);
    window.addEventListener('pagehide', () => {
        clearInterval(scanTimer);
        scanTimer = null;
        stop();
    });
    window.addEventListener('pageshow', () => {
        if (enabled && scanTimer === null) scanTimer = setInterval(scan, 1000);
    });
    window.ArSonPlaySetPcmEnabled = (on, logDiagnostics = false) => {
        diagnostics = logDiagnostics;
        enabled = on;
        if (on) {
            if (scanTimer === null) scanTimer = setInterval(scan, 1000);
            scan();
        } else {
            clearInterval(scanTimer);
            scanTimer = null;
            previousAttempt = null;
            stop();
            if (context?.state === 'running') context.suspend().catch(() => {});
        }
    };
    bridge.postMessage('ready');
})();
