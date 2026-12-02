<script setup lang="ts">
import {onBeforeUnmount,onMounted,ref,watch} from 'vue';
import {api,message} from '../api';
import {t} from '../i18n';
import type {Camera} from '../types';
import Icon from './Icon.vue';

const props=defineProps<{camera?:Camera}>();
type Ticket={id:string;codec:string;sampleRate:number;frameSamples:number;maxSeconds:number;expiresAt:string};
const state=ref<'idle'|'starting'|'active'>('idle');const error=ref('');const codec=ref('');const remaining=ref(0);
const available=window.isSecureContext && typeof navigator.mediaDevices?.getUserMedia==='function' && typeof window.AudioContext==='function';
let generation=0,ctx:AudioContext|undefined,stream:MediaStream|undefined,node:AudioWorkletNode|undefined;
let source:MediaStreamAudioSourceNode|undefined,gain:GainNode|undefined,ticket:Ticket|undefined,endpoint='',timer:number|undefined,deadline=0;
let request:AbortController|undefined,pending:ArrayBuffer|undefined,sending=false;
let startTimeout:number|undefined;
function releaseSession(base:string,id:string){
 void fetch('/api'+base+'/'+encodeURIComponent(id)+'/stop',{method:'POST',credentials:'same-origin',headers:{'X-EX-Vision':'1'},keepalive:true}).catch(()=>{});
}
function stop(reason=''){
 generation++;clearInterval(timer);timer=undefined;clearTimeout(startTimeout);startTimeout=undefined;
 request?.abort();request=undefined;pending=undefined;sending=false;
 if(node){node.port.onmessage=null;node.disconnect();node=undefined;}
 source?.disconnect();source=undefined;gain?.disconnect();gain=undefined;
 stream?.getTracks().forEach(track=>track.stop());stream=undefined;
 if(ctx){void ctx.close().catch(()=>{});ctx=undefined;}
 if(ticket)releaseSession(endpoint,ticket.id);
 ticket=undefined;endpoint='';state.value='idle';codec.value='';remaining.value=0;
 if(reason)error.value=reason;
}
async function transmit(buffer:ArrayBuffer,g:number){
 if(g!==generation||!ticket||state.value!=='active')return;
 if(sending){pending=buffer;return;} // latest-only backlog, never accumulate microphone audio
 sending=true;const abort=new AbortController();request=abort;
 const timeout=window.setTimeout(()=>abort.abort(),3000);
 try{
  const response=await fetch('/api'+endpoint+'/'+encodeURIComponent(ticket.id)+'/audio',{method:'POST',credentials:'same-origin',
    headers:{'Content-Type':'application/octet-stream','X-EX-Vision':'1'},body:buffer,signal:abort.signal});
  if(response.status===401)window.dispatchEvent(new Event('vision:unauthorized'));
  if(!response.ok){const detail=await response.json().catch(()=>({message:response.statusText}));throw new Error(detail.message||response.statusText);}
 }catch(e){if(g===generation)stop(message(e));}
 finally{
  clearTimeout(timeout);
  if(g===generation){sending=false;request=undefined;if(pending){const next=pending;pending=undefined;void transmit(next,g);}}
 }
}
async function start(){
 if(!props.camera?.enabled||state.value!=='idle'||!available)return;
 error.value='';const g=++generation;state.value='starting';
 const base='/cameras/'+encodeURIComponent(props.camera.id)+'/talk';
 try{
  const context=new AudioContext();ctx=context;
  await context.resume();
  if(g!==generation)return;
  if(!context.audioWorklet)throw new Error(t('talkSecureContext'));
  const mic=await navigator.mediaDevices.getUserMedia({audio:{channelCount:1,echoCancellation:true,noiseSuppression:true,autoGainControl:true},video:false});
  if(g!==generation){mic.getTracks().forEach(track=>track.stop());return;}
  stream=mic;
  mic.getTracks().forEach(track=>track.addEventListener('ended',()=>{if(g===generation)stop(t('talkEnded'));},{once:true}));
  startTimeout=window.setTimeout(()=>{if(g===generation)stop(t('talkEnded'));},20000);
  await context.audioWorklet.addModule('/talk-capture.js');
  if(g!==generation)return;
  const abort=new AbortController();request=abort;
  const negotiated=await api<Ticket>(base+'/start',{method:'POST',body:'{}',signal:abort.signal});
  clearTimeout(startTimeout);startTimeout=undefined;request=undefined;
  if(g!==generation){releaseSession(base,negotiated.id);return;}
  endpoint=base;ticket=negotiated;codec.value=negotiated.codec;
  deadline=performance.now()+negotiated.maxSeconds*1000;
  remaining.value=negotiated.maxSeconds;
  source=context.createMediaStreamSource(mic);
  node=new AudioWorkletNode(context,'vision-talk-capture',{numberOfInputs:1,numberOfOutputs:1,outputChannelCount:[1]});
  gain=context.createGain();gain.gain.value=0;
  node.port.onmessage=(event:MessageEvent<ArrayBuffer>)=>{if(event.data instanceof ArrayBuffer)void transmit(event.data,g);};
  state.value='active';source.connect(node);node.connect(gain);gain.connect(context.destination);
  timer=window.setInterval(()=>{if(g!==generation)return;remaining.value=Math.max(0,Math.ceil((deadline-performance.now())/1000));if(!remaining.value)stop(t('talkEnded'));},200);
 }catch(e){if(g===generation)stop(message(e));}
}
function hidden(){if(document.hidden&&state.value!=='idle')stop();}
function pagehide(){stop();}
watch([()=>props.camera?.id,()=>props.camera?.updatedAt,()=>props.camera?.enabled],()=>{stop();error.value='';});
onMounted(()=>{document.addEventListener('visibilitychange',hidden);window.addEventListener('pagehide',pagehide);});
onBeforeUnmount(()=>{document.removeEventListener('visibilitychange',hidden);window.removeEventListener('pagehide',pagehide);stop();});
</script>
<template>
<section v-if="camera?.enabled" class="talk-panel">
 <h3>{{t('talk')}}</h3>
 <p class="hint">{{t('talkProtocolHint')}}</p>
 <p v-if="!available" class="hint">{{t('talkSecureContext')}}</p>
 <div v-if="state==='active'" class="talk-state"><span class="talk-pulse"></span><strong>{{t('talkActive')}}</strong><small>{{codec}} · {{remaining}}s</small></div>
 <button v-if="state==='idle'" class="primary small full-width" :disabled="!available" @click="start"><Icon name="mic" :size="15"/>{{t('startTalk')}}</button>
 <button v-else class="subtle small full-width talk-stop" @click="stop()"><Icon name="mic" :size="15"/>{{t(state==='starting'?'cancel':'stopTalk')}}</button>
 <p v-if="state==='starting'" class="hint">{{t('talkNegotiating')}}</p>
 <p v-if="error" class="alert error" role="alert">{{error}}</p>
</section>
</template>
