<script setup lang="ts">
import {computed, ref, watch, onBeforeUnmount} from 'vue';
import {api,post,message} from '../api';
import {t} from '../i18n';
import type {Camera,DeviceCapabilities,PtzPreset} from '../types';
import Icon from './Icon.vue';
const props=defineProps<{camera?:Camera}>();
const emit=defineEmits<{close:[]}>();
const capabilities=ref<DeviceCapabilities>();const profile=ref('');const presets=ref<PtzPreset[]>([]);const presetToken=ref('');const name=ref('');const speed=ref(.4);
const busy=ref(false);const inspecting=ref(false);const error=ref('');let generation=0;
const selected=computed(()=>capabilities.value?.profiles.find(p=>p.profileToken===profile.value));
const prefix=computed(()=>'/cameras/'+encodeURIComponent(props.camera?.id||'')+'/control');
async function inspect(){
 const g=++generation;capabilities.value=undefined;profile.value='';presets.value=[];presetToken.value='';error.value='';busy.value=false;inspecting.value=false;
 if(!props.camera?.enabled||!props.camera.onvifUrl)return;
 inspecting.value=true;
 try{const result=await api<DeviceCapabilities>(prefix.value+'/capabilities');if(g!==generation)return;capabilities.value=result;profile.value=(result.profiles.find(p=>p.ptz)||result.profiles[0])?.profileToken||'';}
 catch(e){if(g===generation)error.value=message(e);}finally{if(g===generation)inspecting.value=false;}
}
async function loadPresets(){
 presets.value=[];presetToken.value='';if(!selected.value?.ptz)return;
 const g=generation,p=profile.value;
 try{const result=await api<PtzPreset[]>(prefix.value+'/presets?profile='+encodeURIComponent(p));if(g===generation&&p===profile.value)presets.value=result;}
 catch(e){if(g===generation&&p===profile.value)error.value=message(e);}
}
async function action(path:string,body:Record<string,unknown>={},reload=false){
 if(busy.value||!selected.value?.ptz)return;
 const g=generation;busy.value=true;error.value='';
 try{await post(prefix.value+path,{profileToken:profile.value,...body});if(g===generation&&reload)await loadPresets();}
 catch(e){if(g===generation)error.value=message(e);}finally{if(g===generation)busy.value=false;}
}
function move(pan:number,tilt:number,zoom:number){void action('/move',{pan:pan*speed.value,tilt:tilt*speed.value,zoom:zoom*speed.value,millis:350});}
async function save(){const value=name.value.trim();if(!value)return;await action('/presets',{name:value},true);if(!error.value)name.value='';}
watch([()=>props.camera?.id,()=>props.camera?.updatedAt],inspect,{immediate:true});
watch(profile,loadPresets);
onBeforeUnmount(()=>generation++);
</script>
<template>
<aside class="control-panel">
  <header class="control-heading"><div><h2>{{t('deviceControl')}}</h2><small>{{camera?.name||t('noSelectedCamera')}}</small></div><span class="spacer"></span><button class="icon-button" :title="t('close')" @click="emit('close')"><Icon name="close"/></button></header>
  <div v-if="!camera?.enabled||!camera.onvifUrl" class="hint">{{t('onvifRequired')}}</div>
  <template v-else>
    <button class="subtle small full-width" :disabled="inspecting||busy" @click="inspect"><Icon name="refresh" :size="14"/>{{inspecting?t('working'):t('inspectDevice')}}</button>
    <p v-if="error" class="alert error" role="alert">{{error}}</p>
    <template v-if="capabilities">
      <label>{{t('profile')}}<select v-model="profile" :disabled="busy"><option v-for="p in capabilities.profiles" :key="p.profileToken" :value="p.profileToken">{{p.name||p.profileToken}}</option></select></label>
      <h3>{{t('ptz')}}</h3>
      <p v-if="!selected?.ptz" class="hint">{{t('ptzUnavailable')}}</p>
      <template v-else>
        <div class="ptz-pad">
          <span/><button :disabled="busy" :title="t('tiltUp')" @click="move(0,1,0)">▲</button><span/>
          <button :disabled="busy" :title="t('panLeft')" @click="move(-1,0,0)">◀</button><button :disabled="busy" :title="t('stopMove')" @click="action('/stop')">■</button><button :disabled="busy" :title="t('panRight')" @click="move(1,0,0)">▶</button>
          <span/><button :disabled="busy" :title="t('tiltDown')" @click="move(0,-1,0)">▼</button><span/>
        </div>
        <label>{{t('speedControl')}} · {{Math.round(speed*100)}}%<input v-model.number="speed" type="range" min=".1" max="1" step=".1"/></label>
        <div class="control-row"><button :disabled="busy" class="subtle small" @click="move(0,0,-1)">{{t('opticalZoomOut')}}</button><button :disabled="busy" class="subtle small" @click="move(0,0,1)">{{t('opticalZoomIn')}}</button></div>
        <h3>{{t('presets')}}</h3>
        <select v-model="presetToken" :aria-label="t('presets')" class="full-width" :disabled="busy"><option value="">—</option><option v-for="p in presets" :key="p.token" :value="p.token">{{p.name||p.token}}</option></select>
        <div class="control-row"><button class="subtle small" :disabled="busy||!presetToken" @click="action('/presets/goto',{token:presetToken})">{{t('goPreset')}}</button><button class="subtle small" :disabled="busy||!presetToken" @click="action('/presets/remove',{token:presetToken},true)">{{t('remove')}}</button></div>
        <form @submit.prevent="save"><input v-model="name" :placeholder="t('presetName')" maxlength="160" class="full-width"/><button class="primary small full-width" :disabled="busy||!name.trim()">{{t('savePreset')}}</button></form>
      </template>
      <h3>{{t('details')}}</h3>
      <dl class="detail-list"><div><dt>{{t('eventService')}}</dt><dd>{{t(capabilities.eventService?'capabilityAdvertised':'capabilityMissing')}}</dd></div><div><dt>{{t('audioInput')}}</dt><dd>{{t(selected?.audioInput?'capabilityAdvertised':'capabilityMissing')}}</dd></div><div><dt>{{t('audioOutput')}}</dt><dd>{{t(selected?.audioOutput?'capabilityAdvertised':'capabilityMissing')}}</dd></div></dl>
      <p class="hint">{{t('audioListenHint')}}</p><p v-if="!capabilities.talkImplemented" class="hint">{{t('talkUnavailable')}}</p>
    </template>
  </template>
</aside>
</template>
