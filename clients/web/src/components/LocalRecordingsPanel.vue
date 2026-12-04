<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from 'vue';
import { bytes } from '../api';
import { t } from '../i18n';
import { directLocalFile, setDirectLocalFile, downloadLocalClip, localClips, localPanelOpen, localLibraryError, localLibraryLoading, readLocalClip, refreshLocalLibrary, removeLocalClip, stopLocalClip, supportsDirectFile, type LocalClip } from '../local-recording';
import Icon from './Icon.vue';
const directAvailable=computed(supportsDirectFile);
const label=(state:string)=>t(state==='recording'?'localRecordingActive':state==='finalizing'?'localFinalizing':state==='ready'?'localReady':state==='saved'?'localSaved':state==='interrupted'?'localInterrupted':'localRecordingFailed');
const error=ref(''),query=ref(''),preview=ref(''),previewId=ref(''),busy=ref('');
const finished=computed(()=>localClips.filter(c=>c.persisted&&c.state==='ready'));
const total=computed(()=>finished.value.reduce((sum,c)=>sum+c.bytes,0));
const filtered=computed(()=>localClips.filter(clip=>[clip.camera,clip.filename,new Date(clip.startedAt).toLocaleString()].some(value=>value.toLowerCase().includes(query.value.toLowerCase()))));
let generation=0;
function closePreview(){generation++;if(preview.value)URL.revokeObjectURL(preview.value);preview.value='';previewId.value='';}
watch(localPanelOpen,value=>{error.value='';if(value)void refreshLocalLibrary();else{closePreview();query.value='';}});
onBeforeUnmount(closePreview);
async function act(clip:LocalClip,work:()=>Promise<void>){
  if(busy.value)return;
  busy.value=clip.id;error.value='';
  try{await work();}catch{error.value=t('localRecordingFailed');}finally{busy.value='';}
}
async function play(clip:LocalClip){await act(clip,async()=>{
  closePreview();const current=++generation;const blob=await readLocalClip(clip);
  if(current!==generation||!localPanelOpen.value)return;
  previewId.value=clip.id;preview.value=URL.createObjectURL(blob);
});}
async function remove(clip:LocalClip){await act(clip,async()=>{
  if(!window.confirm(t('localConfirmRemove')))return;
  if(previewId.value===clip.id)closePreview();await removeLocalClip(clip);
});}
</script>
<template>
  <Teleport to="body">
    <div v-if="localPanelOpen" class="modal-backdrop local-recordings-backdrop">
      <section class="modal local-recordings-modal" role="dialog" aria-modal="true" :aria-label="t('localRecordings')">
        <header class="modal-header"><div class="title-icon"><Icon name="storage"/></div><div><h2>{{t('localRecordings')}}</h2><small class="hint">{{finished.length}} {{t('localSavedCount')}} · {{bytes(total)}}</small></div><span class="spacer"></span><button class="icon-button" :aria-label="t('close')" @click="localPanelOpen=false"><Icon name="close"/></button></header>
        <div class="modal-body">
          <p class="hint">{{t('localRecordingHint')}}</p>
          <label v-if="directAvailable" class="toggle-row">{{t('localDirectFile')}}<input type="checkbox" :checked="directLocalFile" @change="setDirectLocalFile(($event.target as HTMLInputElement).checked)"/></label>
          <p class="hint">{{t('localBufferHint')}}</p>
          <div v-if="localLibraryError||error" class="alert error" role="alert">{{localLibraryError||error}}</div>
          <div class="local-clip-toolbar"><div class="search-field"><Icon name="search" :size="16"/><input v-model="query" :placeholder="t('localSearch')" :aria-label="t('localSearch')"/></div><button class="icon-button" :title="t('refresh')" :aria-label="t('refresh')" :disabled="localLibraryLoading" @click="refreshLocalLibrary"><Icon name="refresh"/></button></div>
          <div v-if="preview" class="local-clip-preview"><div class="row-actions"><strong>{{t('localPreview')}}</strong><span class="spacer"></span><button class="icon-button" :title="t('close')" :aria-label="t('close')" @click="closePreview"><Icon name="close"/></button></div><video :src="preview" controls autoplay playsinline preload="metadata" @error="error=t('videoError')"/></div>
          <p v-if="localLibraryLoading&&!localClips.length" class="hint">{{t('loading')}}</p>
          <p v-else-if="!filtered.length" class="hint">{{query?t('localNoMatches'):t('localEmpty')}}</p>
          <div v-for="clip in filtered" :key="clip.id" class="local-clip-row" :data-local-clip-state="clip.state">
            <div class="local-clip-info"><strong>{{clip.camera}}</strong><small>{{new Date(clip.startedAt).toLocaleString()}} · {{bytes(clip.bytes)}} · {{label(clip.state)}}</small><small v-if="clip.filename">{{clip.filename}}</small><small v-if="clip.reason">{{clip.reason}}</small><small v-if="clip.error" role="alert">{{clip.error}}</small><small v-if="clip.downloadRequested">{{t('localDownloadRequested')}}</small></div>
            <div class="local-clip-actions">
              <button v-if="clip.state==='recording'" class="subtle small" @click="stopLocalClip(clip.id)">{{t('stopLocalRecording')}}</button>
              <button v-if="clip.state==='ready'" class="subtle small" :disabled="!!busy" @click="play(clip)"><Icon name="play" :size="14"/>{{t('localPreview')}}</button>
              <button v-if="clip.state==='ready'" class="primary small" :disabled="!!busy" @click="act(clip,()=>downloadLocalClip(clip))">{{t('downloadLocalClip')}}</button>
              <button v-if="clip.state!=='recording'&&clip.state!=='finalizing'" class="icon-button danger-text" :disabled="!!busy" :title="t('localRemove')" :aria-label="t('localRemove')" @click="remove(clip)"><Icon name="trash" :size="16"/></button>
            </div>
          </div>
        </div>
        <footer class="modal-footer"><button class="subtle" @click="localPanelOpen=false">{{t('close')}}</button></footer>
      </section>
    </div>
  </Teleport>
</template>
<style scoped>
.local-recordings-backdrop{z-index:1000}.local-recordings-modal{width:min(760px,calc(100vw - 24px));max-height:85vh}.local-clip-toolbar{display:flex;gap:8px;align-items:center;margin:12px 0}.local-clip-toolbar .search-field{flex:1;min-width:0}.local-clip-preview{padding:10px;background:var(--surface-raised);border:1px solid var(--line);border-radius:6px;margin:12px 0}.local-clip-preview video{width:100%;max-height:36vh;background:#000;display:block}.local-clip-row{display:flex;align-items:flex-start;gap:8px;border-top:1px solid var(--line);padding:12px 0}.local-clip-info{flex:1;min-width:0;overflow-wrap:anywhere}.local-clip-info small{display:block;margin-top:4px;color:var(--muted)}.local-clip-actions{display:flex;align-items:center;gap:6px;flex-wrap:wrap;justify-content:flex-end}.local-recordings-modal .modal-body{overflow-y:auto}@media(max-width:500px){.local-clip-row{flex-direction:column}.local-clip-actions{justify-content:flex-start}}
</style>
