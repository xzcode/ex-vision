// AudioWorklet: average the source into 8 kHz mono and emit 100 ms PCM16 LE blocks.
// No audio is written to disk, played locally, or sent anywhere by the worklet itself.
class VisionTalkCapture extends AudioWorkletProcessor {
  constructor() {
    super();
    this.phase=0;this.sum=0;this.count=0;this.buffer=new ArrayBuffer(1600);this.view=new DataView(this.buffer);this.index=0;
  }
  process(inputs,outputs) {
    const input=inputs[0]?.[0];
    if(input){
      for(const sample of input){
        this.sum+=sample;this.count++;this.phase+=8000;
        if(this.phase>=sampleRate){
          this.phase-=sampleRate;
          const v=Math.max(-1,Math.min(1,this.sum/this.count));
          this.view.setInt16(this.index*2,Math.round(v*(v<0?32768:32767)),true);
          this.index++;this.sum=0;this.count=0;
          if(this.index===800){
            this.port.postMessage(this.buffer,[this.buffer]);
            this.buffer=new ArrayBuffer(1600);this.view=new DataView(this.buffer);this.index=0;
          }
        }
      }
    }
    for(const channel of outputs[0]||[])channel.fill(0);
    return true;
  }
}
registerProcessor('vision-talk-capture',VisionTalkCapture);
