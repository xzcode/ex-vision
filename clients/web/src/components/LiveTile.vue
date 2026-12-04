<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue';
import { api, message, post } from '../api';
import { t } from '../i18n';
import { LivePlayer } from '../media';
import type { PlayerState } from '../media';
import type { Camera, StreamInfo, StreamState } from '../types';
import Icon from './Icon.vue';
import { startLocalClip, supportsLocalRecording, type LocalSession, type LocalClip } from '../local-recording';
const props = defineProps<{camera?: Camera; state?: StreamState; index: number; selected: boolean; single: boolean}>();
const emit = defineEmits<{select: []; remove: []; drop: [id: string]}>();
const video = ref<HTMLVideoElement>(); const tile = ref<HTMLElement>();
const quality = ref<'auto'|'main'|'sub'>('auto'); const muted = ref(true); const zoom = ref(1); const pan = ref({x:0,y:0});
const playerState = ref<PlayerState>({state:'connecting'}); const detail = ref(''); const busy = ref(false); const dragging = ref(false);
let localSession:LocalSession|undefined; const localEntry=ref<LocalClip>();const localStarting=ref(false);
function stopLocal(reason?:string){localSession?.stop(reason);}
async function toggleLocal(){
  if(localSession){stopLocal();return;}
  if(localStarting.value||!video.value||!props.camera||playerState.value.state!=='playing')return;
  localStarting.value=true;const g=generation,source=video.value,id=props.camera.id;
  try{const session=await startLocalClip(source,props.camera.name,()=>g===generation&&video.value===source&&props.camera?.id===id&&playerState.value.state==='playing');
    if(session){localSession=session;localEntry.value=session.clip;if(g!==generation||video.value!==source||props.camera?.id!==id||playerState.value.state!=='playing')session.stop(t('localSourceEnded'));void session.done.then(()=>{if(localSession===session){localSession=undefined;localEntry.value=undefined;}});}
  }finally{localStarting.value=false;}
}
let player: LivePlayer | undefined; let generation = 0; let tokenTimer: number | undefined; let sessionTimer: number | undefined;
const chosenQuality = computed(() => quality.value === 'auto' ? (!props.single && props.camera?.subStreamUrl ? 'sub' : 'main') : quality.value);
async function connect() {
  stopLocal(t('localSourceEnded'));
  const current = ++generation; player?.stop(); player = undefined; clearInterval(tokenTimer); clearTimeout(sessionTimer); detail.value = ''; zoom.value = 1;
  await nextTick();
  if (!props.camera || !video.value || !props.camera.enabled) return;
  playerState.value = {state:'connecting'};
  try {
    const info = await api<StreamInfo>(`/cameras/${props.camera.id}/stream?quality=${chosenQuality.value}`);
    if (current !== generation || !video.value) return;
    if (info.status === 'DISABLED') {playerState.value = {state:'error'}; return;}
    player = new LivePlayer(video.value, value => {if (current === generation) playerState.value = value;});
    void player.start(info);
    // Renew only this viewing session before ticket expiry, without touching the recording path.
    const expiresIn = Date.parse(info.expiresAt) - Date.now();
    sessionTimer = window.setTimeout(() => {if (current === generation) void connect();}, Math.max(15000,Math.min(8*60*1000,Number.isFinite(expiresIn)?expiresIn-60000:8*60*1000)));
    tokenTimer = window.setInterval(async () => {
      if (!props.camera || current !== generation) return;
      try {const renewed = await api<StreamInfo>(`/cameras/${props.camera.id}/stream?quality=${chosenQuality.value}`); if (current === generation) player?.updateToken(renewed.token);} catch { /* playback reports its own error */ }
    }, 4 * 60 * 1000);
  } catch(error) {if (current === generation) {detail.value = message(error); playerState.value = {state:'error'};}}
}
async function reconnect() {if (!props.camera || busy.value) return; busy.value = true; try {await post(`/cameras/${props.camera.id}/reconnect`); await connect();} catch(error) {detail.value = message(error);} finally {busy.value = false;}}
function full() {if (!document.fullscreenElement) void tile.value?.requestFullscreen(); else void document.exitFullscreen();}
function snapshot() {
  if (!video.value?.videoWidth || !props.camera) return;
  const canvas = document.createElement('canvas'); canvas.width = video.value.videoWidth; canvas.height = video.value.videoHeight;
  try {canvas.getContext('2d')!.drawImage(video.value,0,0); canvas.toBlob(blob => {
    if (!blob) return; const url = URL.createObjectURL(blob); const a = document.createElement('a'); a.href=url;
    a.download=`${props.camera!.name.replace(/[^\p{L}\p{N}_-]/gu,'_')}_${new Date().toISOString().replace(/[:.]/g,'-')}.png`;
    a.click(); setTimeout(()=>URL.revokeObjectURL(url),1000);
  });} catch(error) {detail.value=message(error);}
}
function changeZoom() {zoom.value = zoom.value >= 3 ? 1 : zoom.value + .5; pan.value={x:0,y:0};}
function movePan(event: PointerEvent) {if (zoom.value <=1 || event.buttons !==1) return; pan.value={x:Math.max(-100,Math.min(100,pan.value.x+event.movementX)),y:Math.max(-100,Math.min(100,pan.value.y+event.movementY))};}
// Compare each scalar independently. App status polling replaces Camera objects;
// a getter returning a new array would restart every viewer on each status poll.
watch([()=>props.camera?.id, ()=>props.camera?.updatedAt, ()=>chosenQuality.value],connect,{immediate:true});
watch(()=>playerState.value.state,state=>{if(state!=='playing')stopLocal(t('localSourceEnded'));},{flush:'sync'});
onBeforeUnmount(()=>{generation++; stopLocal(t('localSourceEnded')); player?.stop(); clearInterval(tokenTimer); clearTimeout(sessionTimer);});
</script>
<template>
  <section ref="tile" class="live-tile" :class="{selected, empty:!camera, 'drag-over':dragging}" :data-local-recording-state="localEntry?.state" :data-local-bytes="localEntry?.bytes" :data-player-state="playerState.state" :data-player-phase="playerState.phase" :data-player-transport="playerState.transport" :data-player-fallback="playerState.fallbackReason" @click="emit('select')" @dblclick="camera && full()" @dragover.prevent="dragging=true" @dragleave="dragging=false" @drop.prevent="dragging=false; emit('drop',$event.dataTransfer?.getData('text/camera-id') || '')">
    <template v-if="camera">
      <div class="tile-top"><span class="dot" :class="playerState.state==='playing'?'online':camera.enabled?'offline':'disabled'"></span><strong>{{camera.name}}</strong><span v-if="state?.recording" class="rec-indicator"><i></i> SRV REC</span><span v-if="localEntry?.state==='recording'" class="rec-indicator local-rec-indicator"><i></i> {{t('localRecordingActive')}}</span><span class="tile-quality">{{chosenQuality==='sub'?t('subStream'):t('mainStream')}}</span></div>
      <div class="video-viewport" @pointermove="movePan"><video ref="video" autoplay playsinline :muted="muted" :style="{transform:`translate(${pan.x}px,${pan.y}px) scale(${zoom})`}" /></div>
      <div v-if="!camera.enabled || playerState.state!=='playing'" class="tile-state">
        <span v-if="camera.enabled && playerState.state==='connecting'" class="spinner"></span><Icon v-else name="camera" :size="32"/>
        <strong>{{!camera.enabled?t('disabled'):playerState.state==='connecting'?t('connecting'):t('unavailable')}}</strong>
        <p v-if="playerState.state==='error'" :title="detail || playerState.error">{{detail || t('browserUnsupported')}}</p>
        <button v-if="camera.enabled && playerState.state==='error'" class="small subtle" :disabled="busy" @click.stop="reconnect"><Icon name="refresh" :size="14"/>{{t('retry')}}</button>
      </div>
      <div class="tile-bottom" @click.stop>
        <select v-model="quality" :aria-label="t('quality')"><option value="auto">{{t('autoStream')}}</option><option value="main">{{t('mainStream')}}</option><option value="sub" :disabled="!camera.subStreamUrl">{{t('subStream')}}</option></select>
        <span class="transport">{{playerState.transport || '—'}}</span><span class="spacer"></span>
        <button class="icon-button mute-control" :title="muted?t('unmute'):t('mute')" @click="muted=!muted"><Icon :name="muted?'mute':'volume'" :size="15"/></button>
        <button class="icon-button" :class="{'danger-text':!!localEntry}" :title="localEntry?t('stopLocalRecording'):t('startLocalRecording')" :aria-label="localEntry?t('stopLocalRecording'):t('startLocalRecording')" :disabled="localStarting||localEntry?.state==='finalizing'||(!localEntry&&(playerState.state!=='playing'||!supportsLocalRecording()))" @click="toggleLocal"><Icon :name="localEntry?'stopLocal':'recordLocal'" :size="15"/></button>
        <button class="icon-button snapshot-control" :title="t('snapshot')" :disabled="playerState.state!=='playing'" @click="snapshot"><Icon name="snapshot" :size="15"/></button>
        <button class="icon-button zoom-control" :title="`${t('zoomIn')} · ${zoom}×`" @click="changeZoom"><Icon name="zoom" :size="15"/></button>
        <button class="icon-button reconnect-control" :title="t('reconnect')" :disabled="busy" @click="reconnect"><Icon name="refresh" :size="15"/></button>
        <button class="icon-button" :title="t('fullscreen')" @click="full"><Icon name="fullscreen" :size="15"/></button>
        <button class="icon-button" :title="t('removeTile')" @click="emit('remove')"><Icon name="close" :size="15"/></button>
      </div>
      <span v-if="zoom>1" class="zoom-label" @click.stop="zoom=1; pan={x:0,y:0}" :title="t('resetZoom')">{{zoom}}×</span>
    </template>
    <div v-else class="tile-empty"><Icon name="plus" :size="26"/><span>{{t('dropCamera')}}</span><small>{{String(index+1).padStart(2,'0')}}</small></div>
  </section>
</template>
