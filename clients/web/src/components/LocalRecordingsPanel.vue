<script setup lang="ts">
import { computed } from 'vue';
import { bytes } from '../api';
import { t } from '../i18n';
import { directLocalFile, downloadLocalClip, localClips, localPanelOpen, removeLocalClip, stopLocalClip, supportsDirectFile } from '../local-recording';
import Icon from './Icon.vue';
const directAvailable=computed(supportsDirectFile);
const label=(state:string)=>t(state==='recording'?'localRecordingActive':state==='finalizing'?'localFinalizing':state==='ready'?'localReady':state==='saved'?'localSaved':'localRecordingFailed');
</script>
<template>
  <Teleport to="body">
    <div v-if="localPanelOpen" class="modal-backdrop local-recordings-backdrop">
      <section class="modal local-recordings-modal" role="dialog" aria-modal="true" :aria-label="t('localRecordings')">
        <header class="modal-header"><div class="title-icon"><Icon name="storage"/></div><h2>{{t('localRecordings')}}</h2><span class="spacer"></span><button class="icon-button" :aria-label="t('close')" @click="localPanelOpen=false"><Icon name="close"/></button></header>
        <div class="modal-body">
          <p class="hint">{{t('localRecordingHint')}}</p>
          <label v-if="directAvailable" class="toggle-row">{{t('localDirectFile')}}<input type="checkbox" v-model="directLocalFile"/></label>
          <p class="hint">{{t('localBufferHint')}}</p>
          <p v-if="!localClips.length" class="hint">{{t('localEmpty')}}</p>
          <div v-for="clip in localClips" :key="clip.id" class="local-clip-row" :data-local-clip-state="clip.state">
            <div class="local-clip-info"><strong>{{clip.camera}}</strong><small>{{new Date(clip.startedAt).toLocaleString()}} · {{bytes(clip.bytes)}} · {{label(clip.state)}}</small><small v-if="clip.filename">{{clip.filename}}</small><small v-if="clip.reason">{{clip.reason}}</small><small v-if="clip.error" role="alert">{{clip.error}}</small><small v-if="clip.downloadRequested">{{t('localDownloadRequested')}}</small></div>
            <div class="local-clip-actions">
              <button v-if="clip.state==='recording'" class="subtle small" @click="stopLocalClip(clip.id)">{{t('stopLocalRecording')}}</button>
              <button v-if="clip.state==='ready'" class="primary small" @click="downloadLocalClip(clip)">{{t('downloadLocalClip')}}</button>
              <button v-if="clip.state!=='recording'&&clip.state!=='finalizing'" class="icon-button" :title="t('localRemove')" :aria-label="t('localRemove')" @click="removeLocalClip(clip)"><Icon name="trash" :size="16"/></button>
            </div>
          </div>
        </div>
        <footer class="modal-footer"><button class="subtle" @click="localPanelOpen=false">{{t('close')}}</button></footer>
      </section>
    </div>
  </Teleport>
</template>
<style scoped>
.local-recordings-backdrop{z-index:1000}.local-recordings-modal{width:min(640px,calc(100vw - 24px));max-height:85vh}.local-clip-row{display:flex;align-items:flex-start;gap:8px;border-top:1px solid var(--line);padding:12px 0}.local-clip-info{flex:1;min-width:0;overflow-wrap:anywhere}.local-clip-info small{display:block;margin-top:4px;color:var(--muted)}.local-clip-actions{display:flex;align-items:center;gap:6px;flex-wrap:wrap;justify-content:flex-end}.local-recordings-modal .modal-body{overflow-y:auto}
</style>
