<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { api, message, post } from '../api'; import { t } from '../i18n';
import type { Camera, CameraInput, OnvifProfile } from '../types'; import Icon from './Icon.vue';
const props=defineProps<{camera?:Camera; endpoint?:string; serverRecordingEnabled?:boolean}>(); const emit=defineEmits<{close:[];saved:[]}>();
const defaults:CameraInput={name:'',groupName:'Default',rtspUrl:'',subStreamUrl:'',onvifUrl:props.endpoint||'',username:'',password:'',enabled:true,recordingMode:'OFF',retentionDays:7,timezone:Intl.DateTimeFormat().resolvedOptions().timeZone||'UTC',scheduleStart:'00:00',scheduleEnd:'00:00',scheduleDays:[1,2,3,4,5,6,7]};
const form=reactive<CameraInput>({...defaults,...props.camera,password:'',scheduleDays:[...(props.camera?.scheduleDays||defaults.scheduleDays)]});
const saving=ref(false);const reading=ref(false);const error=ref('');const profiles=ref<OnvifProfile[]>([]);const deviceInfo=ref('');
const days=computed(()=>[t('monday'),t('tuesday'),t('wednesday'),t('thursday'),t('friday'),t('saturday'),t('sunday')]);
function toggleDay(day:number){form.scheduleDays=form.scheduleDays.includes(day)?form.scheduleDays.filter(value=>value!==day):[...form.scheduleDays,day].sort();}
async function save(){error.value='';saving.value=true;try{
  for(const raw of [form.rtspUrl,form.subStreamUrl,form.onvifUrl].filter(Boolean)){const url=new URL(raw);if(url.username||url.password)throw new Error(t('removeCredentials'));}
  const body:CameraInput={name:form.name,groupName:form.groupName,rtspUrl:form.rtspUrl.trim(),subStreamUrl:form.subStreamUrl?.trim()||'',onvifUrl:form.onvifUrl?.trim()||'',username:form.username||'',password:form.password,enabled:form.enabled,recordingMode:form.recordingMode,retentionDays:Number(form.retentionDays),timezone:form.timezone,scheduleStart:form.scheduleStart,scheduleEnd:form.scheduleEnd,scheduleDays:form.scheduleDays};
  if(props.camera)await api(`/cameras/${props.camera.id}`,{method:'PUT',body:JSON.stringify(body)});else await post('/cameras',body);emit('saved');
}catch(e){error.value=message(e);}finally{saving.value=false;}}
async function readProfiles(){reading.value=true;error.value='';try{const result=await post<{manufacturer:string;model:string;profiles:OnvifProfile[]}>('/onvif/profiles',{endpoint:form.onvifUrl,username:form.username,password:form.password});profiles.value=result.profiles;deviceInfo.value=`${result.manufacturer||''} ${result.model||''}`.trim();}catch(e){error.value=message(e);}finally{reading.value=false;}}
</script>
<template>
  <div class="modal-backdrop"><section class="modal camera-modal" role="dialog" aria-modal="true" :aria-label="camera?t('editCamera'):t('addCamera')">
    <header class="modal-header"><div class="title-icon"><Icon name="camera" :size="23"/></div><div><span class="eyebrow">EX VISION</span><h2>{{camera?t('editCamera'):t('addCamera')}}</h2></div><span class="spacer"></span><button class="icon-button" :aria-label="t('close')" @click="emit('close')"><Icon name="close"/></button></header>
    <form @submit.prevent="save" class="camera-form">
      <div class="modal-body">
        <div v-if="error" class="alert error" role="alert"><Icon name="warning"/>{{error}}</div>
        <div class="form-grid"><label>{{t('name')}}<input v-model="form.name" required maxlength="160" autofocus placeholder="Front entrance"/></label><label>{{t('group')}}<input v-model="form.groupName" maxlength="100" placeholder="Default"/></label></div>
        <div class="form-section"><h3>{{t('connection')}}</h3><label>{{t('rtspUrl')}}<input v-model="form.rtspUrl" required type="url" placeholder="rtsp://192.168.1.100:554/stream1" spellcheck="false" autocomplete="off"/></label><label>{{t('subStreamUrl')}} <span class="optional">{{t('optional')}}</span><input v-model="form.subStreamUrl" type="url" placeholder="rtsp://192.168.1.100:554/stream2" spellcheck="false" autocomplete="off"/></label>
          <div class="form-grid"><label>{{t('username')}}<input v-model="form.username" autocomplete="off"/></label><label>{{t('password')}}<input v-model="form.password" type="password" autocomplete="new-password" :placeholder="camera?.hasPassword?t('passwordKeep'):''"/></label></div>
          <label>{{t('onvifUrl')}} <span class="optional">{{t('optional')}}</span><div class="input-action"><input v-model="form.onvifUrl" type="url" placeholder="http://192.168.1.100/onvif/device_service" spellcheck="false"/><button type="button" class="subtle" :disabled="reading||!form.onvifUrl" @click="readProfiles"><span v-if="reading" class="spinner small"></span><Icon v-else name="network" :size="16"/>{{t('profiles')}}</button></div></label>
          <div v-if="profiles.length" class="profile-list"><strong>{{deviceInfo}}</strong><div v-for="profile in profiles" :key="profile.token" class="profile-row"><span>{{profile.name}}<small>{{profile.width||'—'}} × {{profile.height||'—'}}</small></span><button type="button" class="small subtle" @click="form.rtspUrl=profile.rtspUrl">{{t('useProfile')}}</button><button type="button" class="small subtle" @click="form.subStreamUrl=profile.rtspUrl">{{t('useSubProfile')}}</button></div></div>
        </div>
        <div v-if="serverRecordingEnabled" class="form-section"><h3>{{t('serverRecording')}}</h3><div class="form-grid"><label>{{t('recordingMode')}}<select v-model="form.recordingMode"><option value="CONTINUOUS">{{t('continuous')}}</option><option value="SCHEDULED">{{t('scheduled')}}</option><option value="OFF">{{t('off')}}</option></select></label><label>{{t('retentionDays')}}<input v-model.number="form.retentionDays" type="number" min="1" max="3650" required/></label></div>
          <template v-if="form.recordingMode==='SCHEDULED'"><div class="form-grid"><label>{{t('scheduleStart')}}<input v-model="form.scheduleStart" type="time" required/></label><label>{{t('scheduleEnd')}}<input v-model="form.scheduleEnd" type="time" required/></label></div><label>{{t('timezone')}}<input v-model="form.timezone" required placeholder="Asia/Kuala_Lumpur"/></label><div class="field-label">{{t('scheduleDays')}}</div><div class="day-buttons"><button v-for="(day,i) in days" :key="i" type="button" :class="{active:form.scheduleDays.includes(i+1)}" @click="toggleDay(i+1)">{{day}}</button></div><p class="hint">{{t('scheduleNote')}}</p></template>
        </div>
        <p v-else class="hint">{{t('serverRecordingDisabledHint')}}</p>
        <label class="toggle-row"><span>{{t('enabled')}}</span><input v-model="form.enabled" type="checkbox" role="switch"/></label>
      </div>
      <footer class="modal-footer"><button type="button" class="subtle" @click="emit('close')">{{t('cancel')}}</button><button class="primary" type="submit" :disabled="saving"><span v-if="saving" class="spinner small"></span>{{saving?t('working'):t('save')}}</button></footer>
    </form>
  </section></div>
</template>
