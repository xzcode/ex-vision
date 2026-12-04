<script setup lang="ts">
import {ref,watch,onMounted,onBeforeUnmount,computed} from 'vue';
import {api,post,message} from '../api';
import {t} from '../i18n';
import type {Camera,AlarmRule,AlarmEvent,EventHealth} from '../types';
import Icon from './Icon.vue';
import AlarmActionsPanel from './AlarmActionsPanel.vue';
const props=defineProps<{cameras:Camera[];serverRecordingEnabled?:boolean}>();
const emit=defineEmits<{review:[cameraId:string,at:string]}>();
const cameraId=ref('');const filterId=ref('');const unacked=ref(false);const rows=ref<AlarmEvent[]>([]);const offset=ref(0);const limit=50;
type Capture={state:string;start?:string;end?:string;coveredSeconds?:number;segments:{id:string}[]};
const capture=ref<Capture>();const captureCamera=ref('');const captureBusy=ref(false);
const captureLabel=computed(()=>t(capture.value?.state==='READY'?'captureReady':capture.value?.state==='PENDING'?'capturePending':capture.value?.state==='PARTIAL'?'capturePartial':capture.value?.state==='UNAVAILABLE'?'captureUnavailable':capture.value?.state==='MISSING'?'captureMissing':'captureNone'));
async function inspectCapture(row:AlarmEvent){captureBusy.value=true;capture.value=undefined;captureCamera.value=row.cameraId;try{capture.value=await api<Capture>('/alarms/'+row.id+'/recording');}catch(e){error.value=message(e);}finally{captureBusy.value=false;}}
const rule=ref<AlarmRule>();const health=ref<EventHealth>();const error=ref('');const ruleError=ref('');const saving=ref(false);const loading=ref(false);let rowGen=0,ruleGen=0,timer:number|undefined;
const eligibleCameras=computed(()=>props.cameras.filter(c=>c.enabled));
const kindLabel=(kind:AlarmEvent['kind'])=>t(kind==='AI_DETECTION'?'aiAlarm':kind==='MOTION'?'motionAlarm':kind==='TAMPER'?'tamperAlarm':kind==='EVENT_UNREACHABLE'?'eventUnreachable':kind==='EVENT_RECOVERED'?'eventRecovered':kind==='STREAM_LOST'?'streamLost':'streamRecovered');
const supportsOnvif=computed(()=>!!props.cameras.find(c=>c.id===cameraId.value)?.onvifUrl);
const healthLabel=computed(()=>t(health.value?.state==='ACTIVE'?'eventActive':health.value?.state==='ERROR'?'eventError':health.value?.state==='DISABLED'?'eventDisabled':'eventIdle'));
function time(value?:string|null){return value?new Date(value).toLocaleString():'—';}
async function load(){
 const g=++rowGen;loading.value=true;
 try{const query=new URLSearchParams({unacknowledged:String(unacked.value),limit:String(limit),offset:String(offset.value)});if(filterId.value)query.set('cameraId',filterId.value);const data=await api<AlarmEvent[]>('/alarms?'+query);if(g===rowGen){rows.value=data;error.value='';}}
 catch(e){if(g===rowGen)error.value=message(e);}finally{if(g===rowGen)loading.value=false;}
}
async function loadRule(){
 const g=++ruleGen;rule.value=undefined;health.value=undefined;ruleError.value='';saving.value=false;if(!cameraId.value)return;
 try{const [r,h]=await Promise.all([api<AlarmRule>('/cameras/'+cameraId.value+'/alarm-rule'),api<EventHealth>('/cameras/'+cameraId.value+'/event-health')]);if(g===ruleGen){rule.value=supportsOnvif.value?r:{...r,motion:false,tamper:false};health.value=h;}}
 catch(e){if(g===ruleGen)ruleError.value=message(e);}
}
async function refreshHealth(){const g=ruleGen,id=cameraId.value;if(!id)return;try{const h=await api<EventHealth>('/cameras/'+id+'/event-health');if(g===ruleGen)health.value=h;}catch{}}
async function save(){if(!rule.value||saving.value)return;const g=ruleGen;const id=cameraId.value;saving.value=true;ruleError.value='';try{const r=await api<AlarmRule>('/cameras/'+id+'/alarm-rule',{method:'PUT',body:JSON.stringify(rule.value)});if(g===ruleGen){rule.value=r;await refreshHealth();}}catch(e){if(g===ruleGen)ruleError.value=message(e);}finally{if(g===ruleGen)saving.value=false;}}
async function ack(id:string){try{await post('/alarms/'+encodeURIComponent(id)+'/acknowledge');await load();}catch(e){error.value=message(e);}}
watch([filterId,unacked],()=>{offset.value=0;void load();});watch(offset,load);watch(cameraId,loadRule);
watch(eligibleCameras,cs=>{if(!cs.some(c=>c.id===cameraId.value))cameraId.value=cs[0]?.id||'';},{immediate:true});
onMounted(()=>{void load();timer=window.setInterval(()=>{if(offset.value===0&&!loading.value)void load();void refreshHealth();},5000);});
onBeforeUnmount(()=>{rowGen++;ruleGen++;clearInterval(timer);});
</script>
<template>
<section class="page alarm-page">
 <header class="page-heading"><div><span class="eyebrow">{{t('alarmHistory')}}</span><h1><Icon name="alarms" :size="23"/>{{t('alarms')}}</h1></div><span class="spacer"/><button class="subtle" :disabled="loading" @click="load"><Icon name="refresh" :size="16"/>{{t('refresh')}}</button></header>
 <div class="alarm-layout">
  <section>
   <div class="table-toolbar alarm-filters"><select v-model="filterId" :aria-label="t('camera')"><option value="">{{t('allCameras')}}</option><option v-for="c in cameras" :key="c.id" :value="c.id">{{c.name}}</option></select><select v-model="unacked" :aria-label="t('allEvents')"><option :value="false">{{t('allEvents')}}</option><option :value="true">{{t('unacknowledged')}}</option></select></div>
   <p v-if="error" class="alert error">{{error}}</p>
   <div class="table-wrap"><table><thead><tr><th>{{t('eventTime')}}</th><th>{{t('camera')}}</th><th>{{t('eventSource')}}</th><th>{{t('connection')}}</th><th class="align-right">{{t('actions')}}</th></tr></thead><tbody>
    <tr v-for="r in rows" :key="r.id"><td><time>{{time(r.eventAt)}}</time><small class="alarm-topic">{{t('receivedTime')}}: {{time(r.receivedAt)}}</small></td><td>{{r.cameraName}}</td><td><strong>{{kindLabel(r.kind)}}</strong><small class="alarm-topic" :title="r.topic">{{r.topic}}</small></td><td><span class="status-pill" :class="r.acknowledgedAt?'completed':'queued'">{{t(r.acknowledgedAt?'acknowledged':'unacknowledged')}}</span></td><td><div class="row-actions"><button class="subtle small" :disabled="!cameras.some(c=>c.id===r.cameraId)" @click="emit('review',r.cameraId,r.eventAt)">{{t('openRecording')}}</button><button class="subtle small" :disabled="captureBusy" @click="inspectCapture(r)">{{t('recordingStatus')}}</button><button v-if="!r.acknowledgedAt" class="subtle small" @click="ack(r.id)">{{t('acknowledge')}}</button></div></td></tr>
    <tr v-if="!rows.length"><td colspan="5" class="empty-note">{{loading?t('loading'):t('noAlarms')}}</td></tr>
   </tbody></table></div>
   <div v-if="capture" class="capture-summary" role="status"><strong>{{captureLabel}}</strong><p v-if="capture.start">{{time(capture.start)}} — {{time(capture.end)}}</p><p v-if="capture.coveredSeconds!==undefined">{{t('captureCoverage')}}: {{capture.coveredSeconds.toFixed(1)}}s</p><button v-if="capture.start&&capture.segments.length" class="subtle small" @click="emit('review',captureCamera,capture.start)">{{t('openRecording')}}</button></div>
   <div class="alarm-pagination"><button class="subtle small" :disabled="offset===0||loading" @click="offset=Math.max(0,offset-limit)">{{t('previousPage')}}</button><small>{{Math.floor(offset/limit)+1}}</small><button class="subtle small" :disabled="rows.length<limit||loading" @click="offset+=limit">{{t('nextPage')}}</button></div>
  </section>
  <aside class="settings-card alarm-rule"><h2><Icon name="settings"/>{{t('alarmRules')}}</h2><label>{{t('camera')}}<select v-model="cameraId"><option value="">—</option><option v-for="c in eligibleCameras" :key="c.id" :value="c.id">{{c.name}}</option></select></label><p v-if="!cameraId" class="hint">{{t('alarmCameraRequired')}}</p><p v-if="ruleError" class="alert error">{{ruleError}}</p>
   <form v-if="rule" @submit.prevent="save"><label class="toggle-row">{{t('enableEvents')}}<input v-model="rule.enabled" type="checkbox" role="switch"/></label><label class="toggle-row">{{t('motionRule')}}<input v-model="rule.motion" type="checkbox" :disabled="!supportsOnvif"/></label><label class="toggle-row">{{t('tamperRule')}}<input v-model="rule.tamper" type="checkbox" :disabled="!supportsOnvif"/></label><label class="toggle-row">{{t('connectionRule')}}<input v-model="rule.connection" type="checkbox"/></label><label>{{t('cooldown')}}<input v-model.number="rule.cooldownSeconds" type="number" min="0" max="3600" required/></label><p class="hint">{{t('streamAlarmHint')}}</p><button class="primary full-width" :disabled="saving">{{saving?t('working'):t('save')}}</button></form>
   <dl v-if="cameraId&&supportsOnvif" class="detail-list"><div><dt>{{t('eventHealth')}}</dt><dd>{{healthLabel}}</dd></div><div v-if="health?.lastSuccess"><dt>{{t('receivedTime')}}</dt><dd>{{time(health.lastSuccess)}}</dd></div></dl><small v-if="health?.error" class="error-text">{{health.error}}</small>
   <AlarmActionsPanel :camera-id="cameraId" :server-recording-enabled="serverRecordingEnabled"/>
  </aside>
 </div>
</section>
</template>
