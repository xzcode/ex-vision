<script setup lang="ts">
import {computed,ref,watch} from 'vue';
import {api,message} from '../api';
import {currentLocale,t} from '../i18n';
const props=defineProps<{cameraId:string;serverRecordingEnabled?:boolean}>();
type Settings={cameraId:string;recording:boolean;preSeconds:number;postSeconds:number;notifyWebhook:boolean};
type Config={enabled:boolean;origin:string;hasUrl:boolean;hasSecret:boolean};
type Delivery={alarmId:string;status:string;attempts:number;updatedAt:string;message:string};
const action=ref<Settings>();const config=ref<Config>();const deliveries=ref<Delivery[]>([]);
const url=ref(''),secret=ref(''),error=ref(''),saved=ref('');const busy=ref(false);let generation=0;
const zh=computed(()=>currentLocale.value==='zh-CN');
const text=computed(()=>zh.value?{
 title:'报警联动',record:'保留事件录像',pre:'事件前（秒）',post:'事件后（秒）',notify:'发送 Webhook 通知',hint:'开启后持续写入循环预录。事件发生时保留前后片段；原有连续和定时录像仍按各自策略保存。首次开启、重启或断流后，预录可能不足。',webhook:'Webhook 接收端',enabled:'启用通知发送',url:'接收地址（留空保留）',secret:'HMAC 签名密钥（至少 32 字符，留空保留）',destination:'当前接收端',queue:'最近投递',attempts:'次尝试',empty:'暂无投递记录',saveDestination:'保存接收端',saveActions:'保存联动',signature:'使用 HMAC-SHA256 签名。接收端应按事件 ID 去重，并校验时间戳。更改接收端会取消尚未发送的旧通知。',recording:'录像状态',configured:'已配置'
}:{title:'Alarm actions',record:'Keep event recordings',pre:'Before the event (seconds)',post:'After the event (seconds)',notify:'Send webhook notification',hint:'Keeps a rolling pre-record buffer and retains footage around each alarm. Continuous and scheduled archives keep their existing policies. The pre-roll may be incomplete after first enable, restart or stream loss.',webhook:'Webhook receiver',enabled:'Enable notification delivery',url:'Receiver URL (blank keeps saved value)',secret:'HMAC signing secret (at least 32 characters; blank keeps saved value)',destination:'Current receiver',queue:'Recent deliveries',attempts:'attempts',empty:'No deliveries yet',saveDestination:'Save receiver',saveActions:'Save actions',signature:'Signed with HMAC-SHA256. Receivers should deduplicate the event ID and verify the timestamp. Changing the receiver cancels queued notifications for the old destination.',recording:'Recording status',configured:'Configured'});
async function load(){const g=++generation;action.value=undefined;error.value='';saved.value='';if(!props.cameraId)return;try{const [a,c,d]=await Promise.all([api<Settings>('/cameras/'+props.cameraId+'/alarm-actions'),api<Config>('/notifications/webhook'),api<Delivery[]>('/notifications/deliveries')]);if(g===generation){action.value=a;config.value=c;deliveries.value=d;}}catch(e){if(g===generation)error.value=message(e);}}
async function saveAction(){if(!action.value)return;const g=generation,id=props.cameraId;busy.value=true;error.value='';saved.value='';try{const value=await api<Settings>('/cameras/'+id+'/alarm-actions',{method:'PUT',body:JSON.stringify(action.value)});if(g===generation){action.value=value;saved.value=t('saved');}}catch(e){if(g===generation)error.value=message(e);}finally{busy.value=false;}}
async function saveConfig(){if(!config.value)return;busy.value=true;error.value='';saved.value='';try{config.value=await api<Config>('/notifications/webhook',{method:'PUT',body:JSON.stringify({enabled:config.value.enabled,url:url.value,secret:secret.value})});url.value='';secret.value='';deliveries.value=await api('/notifications/deliveries');saved.value=t('saved');}catch(e){error.value=message(e);}finally{busy.value=false;}}
watch(()=>props.cameraId,load,{immediate:true});
</script>
<template>
<section v-if="cameraId" class="alarm-actions-panel">
 <h3>{{text.title}}</h3><p v-if="error" class="alert error" role="alert">{{error}}</p><p v-if="saved" role="status">{{saved}}</p>
 <form v-if="action" @submit.prevent="saveAction">
  <template v-if="serverRecordingEnabled"><label class="toggle-row">{{text.record}}<input v-model="action.recording" type="checkbox"/></label>
  <div v-if="action.recording" class="form-grid"><label>{{text.pre}}<input v-model.number="action.preSeconds" type="number" min="0" max="300" required/></label><label>{{text.post}}<input v-model.number="action.postSeconds" type="number" min="1" max="600" required/></label></div>
  <p class="hint">{{text.hint}}</p></template><p v-else class="hint">{{t('serverRecordingDisabledHint')}}</p><label class="toggle-row">{{text.notify}}<input v-model="action.notifyWebhook" type="checkbox"/></label><button class="primary full-width" :disabled="busy">{{text.saveActions}}</button>
 </form>
 <details v-if="config" class="webhook-settings"><summary>{{text.webhook}}</summary><form @submit.prevent="saveConfig">
  <label class="toggle-row">{{text.enabled}}<input v-model="config.enabled" type="checkbox"/></label>
  <p v-if="config.hasUrl" class="hint">{{text.destination}}: {{config.origin}}</p>
  <label>{{text.url}}<input v-model="url" type="url" autocomplete="off" spellcheck="false" placeholder="https://receiver.example/events"/></label>
  <label>{{text.secret}}<input v-model="secret" type="password" autocomplete="new-password" :minlength="secret?32:undefined" maxlength="1024" :placeholder="config.hasSecret?text.configured:''"/></label>
  <p class="hint">{{text.signature}}</p><button class="subtle full-width" :disabled="busy">{{text.saveDestination}}</button>
 </form><h4>{{text.queue}}</h4><p v-if="!deliveries.length" class="hint">{{text.empty}}</p><ul class="delivery-list"><li v-for="item in deliveries.slice(0,10)" :key="item.alarmId"><strong>{{item.status}}</strong> · {{item.attempts}} {{text.attempts}}<small>{{new Date(item.updatedAt).toLocaleString()}} · {{item.message}}</small></li></ul></details>
</section>
</template>
<style scoped>
.alarm-actions-panel{margin-top:22px;border-top:1px solid var(--line);padding-top:16px}.alarm-actions-panel h3{margin-bottom:16px}.alarm-actions-panel input{width:100%}.alarm-actions-panel input[type=checkbox]{width:16px}.webhook-settings{margin-top:20px}.webhook-settings summary{cursor:pointer;color:var(--text-secondary);margin-bottom:14px}.webhook-settings h4{margin-top:18px}.delivery-list{list-style:none;padding:0;max-height:260px;overflow:auto}.delivery-list li{padding:10px 0;border-bottom:1px solid var(--line-soft);font-size:11px}.delivery-list small{display:block;color:var(--muted);overflow-wrap:anywhere;margin-top:4px}
</style>
