import { CosmicAmbientSynth } from './cosmic-synth-core.js';

class CosmicAmbientWorkletProcessor extends AudioWorkletProcessor {
    constructor(options) {
        super();
        const seed = options?.processorOptions?.seed;
        this.synth = new CosmicAmbientSynth(sampleRate, seed);
        this.port.onmessage = (event) => {
            const msg = event.data;
            if (!msg || typeof msg !== 'object') return;
            if (msg.type === 'duck') {
                this.synth.setSubmenuDuck(msg.value);
            }
        };
    }

    process(_inputs, outputs) {
        const output = outputs[0];
        if (!output || output.length === 0) return true;
        const outL = output[0];
        const outR = output[1] || output[0];
        this.synth.renderStereo(outL, outR, outL.length);
        return true;
    }
}

registerProcessor('cosmic-ambient-processor', CosmicAmbientWorkletProcessor);
