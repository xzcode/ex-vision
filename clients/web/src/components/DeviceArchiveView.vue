<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { api, localDateTime, message, post } from '../api';
import { currentLocale, t } from '../i18n';
import type { Camera } from '../types';
import LiveTile from './LiveTile.vue';
const props=defineProps<{cameras:Camera[]}>();
const emit=defineEmits<{changed:[]}>();
const zh=computed(()=>currentLocale.value==='zh-CN');
function tr(en:string,cn:string){return zh.value?cn:en;}
const tab=ref<'onvif'|'gb'>('onvif'), error=ref(''), busy=ref(false), cameraId=ref('');
const start=ref(localDateTime(new Date(Date.now()-5*60*1000))),end=ref(localDateTime());
const deviceCameras=computed(()=>props.cameras.filter(c=>c.enabled&&c.onvifUrl));
type Recording={token:string;name:string;earliest:string|null;latest:string|null;status:string};
const recordings=ref<Recording[]>([]),complete=ref(true),recordingToken=ref('');
const replay=ref<{id:string;url:string;cameraId:string}|null>(null),video=ref<HTMLVideoElement>();
const gbStatus=ref<{enabled:boolean;listening:boolean;serverId:string;realm:string;port:number;transport:string}|null>(null);
type GbDevice={device:{deviceId:string;name:string;enabled:boolean;timezone:string};online:boolean;lastSeen:string|null};
type Channel={deviceId:string;channelId:string;name:string;online:boolean;manufacturer:string;cameraId:string|null};
type Session={id:string;cameraId:string;expiresAt:string|null};
const devices=ref<GbDevice[]>([]),channels=ref<Channel[]>([]),deviceId=ref(''),channelId=ref(''),sessions=ref<Session[]>([]),playing=ref<Camera>();
const gbRecords=ref<{name:string;start:string;end:string;type:string;filePath:string}[]>([]),gbTotal=ref(0),gbTruncated=ref(false);
const provision=ref({deviceId:'',name:'',password:'',enabled:true,timezone:'Asia/Shanghai'});
async function run(work:()=>Promise<void>){if(busy.value)return;busy.value=true;error.value='';try{await work();}catch(e){error.value=message(e);}finally{busy.value=false;}}
async function load(){await Promise.all([api<typeof gbStatus.value>('/gb28181/status').then(v=>gbStatus.value=v),api<GbDevice[]>('/gb28181/devices').then(v=>devices.value=v),api<Session[]>('/gb28181/sessions').then(v=>sessions.value=v)]);}
async function findRecordings(){await stopReplay();await run(async()=>{const r=await api<{recordings:Recording[];complete:boolean}>(`/cameras/${cameraId.value}/archive/recordings`);recordings.value=r.recordings;complete.value=r.complete;recordingToken.value=r.recordings[0]?.token||'';});}
function range(){const from=new Date(start.value),to=new Date(end.value);if(!Number.isFinite(+from)||!Number.isFinite(+to)||+to<=+from||+to-+from>30*60*1000)throw new Error(tr('Choose a valid interval of up to 30 minutes.','请选择不超过 30 分钟的有效录像区间。'));return {start:from.toISOString(),end:to.toISOString()};}
async function startReplay(){await stopReplay();await run(async()=>{const r=await post<{id:string;url:string}>(`/cameras/${cameraId.value}/archive/replay`,{recordingToken:recordingToken.value,...range()});replay.value={...r,cameraId:cameraId.value};});}
async function stopReplay(){const old=replay.value;replay.value=null;if(video.value){video.value.pause();video.value.removeAttribute('src');video.value.load();}if(old)await fetch(`/api/cameras/${old.cameraId}/archive/replay/${old.id}/stop`,{method:'POST',credentials:'same-origin',headers:{'X-EX-Vision':'1'},keepalive:true}).catch(()=>{});}
async function loadChannels(){channels.value=[];gbRecords.value=[];if(!deviceId.value)return;await run(async()=>{channels.value=await api<Channel[]>(`/gb28181/devices/${deviceId.value}/channels`);channelId.value=channels.value[0]?.channelId||'';});}
async function catalog(){await run(async()=>{const r=await post<{channels:Channel[];total:number;truncated:boolean}>(`/gb28181/devices/${deviceId.value}/catalog`);channels.value=r.channels;channelId.value=r.channels[0]?.channelId||'';if(r.truncated)error.value=tr('The device catalog exceeded the bounded response. Saved channels are available.','设备目录超过单次响应上限，已保存的通道仍可使用。');});}
async function saveDevice(){await run(async()=>{await api('/gb28181/devices',{method:'PUT',body:JSON.stringify(provision.value)});provision.value.password='';await load();deviceId.value=provision.value.deviceId;});}
async function removeDevice(){if(!confirm(tr('Remove this GB28181 device and stop its streams?','移除此国标设备并停止视频流？')))return;await run(async()=>{await api(`/gb28181/devices/${deviceId.value}`,{method:'DELETE'});deviceId.value='';channels.value=[];await load();emit('changed');});}
async function playGb(playback:boolean){await run(async()=>{const session=await post<Session>(`/gb28181/devices/${deviceId.value}/channels/${channelId.value}/play`,playback?range():{});playing.value=(await api<Camera[]>('/cameras')).find(c=>c.id===session.cameraId);await load();emit('changed');});}
async function findGb(){await run(async()=>{const r=range();const rows=await api<{records:typeof gbRecords.value;total:number;truncated:boolean}>(`/gb28181/devices/${deviceId.value}/channels/${channelId.value}/recordings?start=${encodeURIComponent(r.start)}&end=${encodeURIComponent(r.end)}`);gbRecords.value=rows.records;gbTotal.value=rows.total;gbTruncated.value=rows.truncated;});}
async function stopGb(session:Session){await run(async()=>{await post(`/gb28181/sessions/${session.id}/stop`);if(playing.value?.id===session.cameraId)playing.value=undefined;await load();emit('changed');});}
function selectGb(row:{start:string;end:string}){const zone=devices.value.find(d=>d.device.deviceId===deviceId.value)?.device.timezone; if(zone && zone!==Intl.DateTimeFormat().resolvedOptions().timeZone && !/[Z+-]\d/.test(row.start)){error.value=tr(`Device times use ${zone}; set the interval below in your local timezone.`,`设备时间使用 ${zone}；请在下方按本地时区填写区间。`);return;}start.value=localDateTime(new Date(row.start));end.value=localDateTime(new Date(row.end));}
watch(cameraId,()=>{recordings.value=[];recordingToken.value='';void stopReplay();});
watch(deviceId,()=>void loadChannels());
watch(tab,()=>void stopReplay());
onMounted(()=>void run(load));onBeforeUnmount(()=>{void stopReplay();});
</script>
<template>
<section class="device-archive">
  <div class="archive-heading"><div><h1>{{tr('Device recordings & GB28181','设备录像与国标接入')}}</h1><p>{{tr('Read camera storage or connect provisioned GB28181 devices.','读取摄像头存储，或接入已配置的 GB28181 设备。')}}</p></div><button :disabled="busy" @click="run(load)">{{t('refresh')}}</button></div>
  <div class="archive-tabs"><button :class="{active:tab==='onvif'}" @click="tab='onvif'">ONVIF Profile G</button><button :class="{active:tab==='gb'}" @click="tab='gb'">GB28181</button></div>
  <p v-if="error" class="archive-error" role="alert">{{error}}</p>
  <div v-if="tab==='onvif'" class="archive-card">
    <h2>{{tr('Camera storage','摄像头存储')}}</h2>
    <div class="archive-form"><label>{{t('camera')}}<select v-model="cameraId"><option value="">{{t('selectCamera')}}</option><option v-for="c in deviceCameras" :key="c.id" :value="c.id">{{c.name}}</option></select></label><button :disabled="busy||!cameraId" @click="findRecordings">{{tr('Read recordings','读取录像')}}</button></div>
    <p class="archive-hint">{{tr('Requires the camera to advertise ONVIF recording search and replay. Replay preserves video encoding; H.264 is recommended for browsers.','需要设备提供 ONVIF 录像搜索与回放服务。回放保留原视频编码，浏览器推荐使用 H.264。')}}</p>
    <p v-if="!complete" class="archive-hint">{{tr('The device search was bounded; this list may not contain all recordings.','搜索已达到本次时长或结果上限，列表可能未包含全部录像。')}}</p>
    <label v-if="recordings.length">{{tr('Recording','设备录像')}}<select v-model="recordingToken"><option v-for="r in recordings" :key="r.token" :value="r.token">{{r.name||r.token}} · {{r.earliest?new Date(r.earliest).toLocaleString():'—'}} → {{r.latest?new Date(r.latest).toLocaleString():'—'}}</option></select></label>
    <div class="archive-form"><label>{{t('start')}}<input v-model="start" type="datetime-local" step="1"></label><label>{{t('end')}}<input v-model="end" type="datetime-local" step="1"></label><button :disabled="busy||!recordingToken" @click="startReplay">{{tr('Play interval','播放区间')}}</button><button v-if="replay" @click="stopReplay">{{t('close')}}</button></div>
    <p class="archive-hint">{{tr('Times use this device’s local timezone. Choose up to 30 minutes; change the interval to seek elsewhere.','时间按当前客户端本地时区显示。每次可播放最多 30 分钟，修改区间可跳转到其他时间。')}}</p>
    <video v-if="replay" ref="video" class="archive-video" :src="replay.url" controls autoplay playsinline @error="error=tr('Device replay failed or uses an unsupported codec. Check the camera recording interval and permissions.','设备回放失败或编码不受支持，请检查录像区间及设备权限。')" />
  </div>
  <template v-else>
    <div class="archive-card"><h2>{{tr('GB28181 receiver','国标接收服务')}}</h2><p v-if="gbStatus">{{gbStatus.listening?tr('Listening','正在监听'):tr('Disabled','未启用')}} · {{gbStatus.serverId}} · {{gbStatus.realm}} · {{gbStatus.transport}} · {{gbStatus.port}}</p><p v-if="!gbStatus?.enabled" class="archive-hint">{{tr('Enable the server’s GB28181 configuration and private RTP media bridge before connecting devices.','请先在服务器配置中启用 GB28181 接收服务及私有 RTP 媒体桥接。')}}</p>
      <form class="archive-form" @submit.prevent="saveDevice"><label>{{tr('Device ID (20 digits)','设备编号（20 位）')}}<input v-model="provision.deviceId" pattern="[0-9]{20}" required maxlength="20"></label><label>{{t('name')}}<input v-model="provision.name" required maxlength="160"></label><label>{{tr('SIP password','SIP 密码')}}<input v-model="provision.password" type="password" autocomplete="new-password" :placeholder="tr('12+ characters; blank preserves saved password','至少 12 个字符；留空保留原密码')"></label><label>{{tr('Device timezone','设备时区')}}<input v-model="provision.timezone" required></label><button :disabled="busy">{{tr('Provision / update','添加 / 更新')}}</button></form>
    </div>
    <div class="archive-card"><div class="archive-form"><label>{{t('devices')}}<select v-model="deviceId"><option value="">{{t('selectCamera')}}</option><option v-for="d in devices" :key="d.device.deviceId" :value="d.device.deviceId">{{d.device.name}} · {{d.online?t('online'):t('offline')}}</option></select></label><button :disabled="busy||!deviceId||!gbStatus?.listening" @click="catalog">{{tr('Refresh catalog','刷新设备目录')}}</button><button :disabled="busy||!deviceId" @click="removeDevice">{{t('remove')}}</button></div>
      <div class="archive-form"><label>{{tr('Channel','通道')}}<select v-model="channelId"><option v-for="c in channels" :key="c.channelId" :value="c.channelId">{{c.name}} · {{c.online?t('online'):t('offline')}}</option></select></label><button :disabled="busy||!channelId||!gbStatus?.listening" @click="playGb(false)">{{tr('Start live stream','启动实时视频')}}</button></div>
      <div class="archive-form"><label>{{t('start')}}<input v-model="start" type="datetime-local" step="1"></label><label>{{t('end')}}<input v-model="end" type="datetime-local" step="1"></label><button :disabled="busy||!channelId||!gbStatus?.listening" @click="findGb">{{tr('Find device recordings','查询设备录像')}}</button><button :disabled="busy||!channelId||!gbStatus?.listening" @click="playGb(true)">{{tr('Play interval','播放区间')}}</button></div>
      <p v-if="gbRecords.length" class="archive-hint">{{gbRecords.length}} / {{gbTotal}} {{gbTruncated?tr('· partial result','· 部分结果'):''}}</p>
      <div v-if="gbRecords.length" class="archive-table"><table><thead><tr><th>{{t('name')}}</th><th>{{t('start')}}</th><th>{{t('end')}}</th><th>{{t('actions')}}</th></tr></thead><tbody><tr v-for="(r,i) in gbRecords" :key="i"><td>{{r.name}}</td><td>{{r.start}}</td><td>{{r.end}}</td><td><button class="small" @click="selectGb(r)">{{tr('Use interval','选择区间')}}</button></td></tr></tbody></table></div>
      <p class="archive-hint">{{tr('Live channels appear in the normal live grid. Stop releases the SIP dialog and RTP receiver. Device playback sessions expire automatically.','实时通道会加入正常实时预览。停止会释放 SIP 会话与 RTP 接收端口，设备回放会话到期自动结束。')}}</p>
      <div v-if="playing" class="archive-live"><LiveTile :camera="playing" :index="0" :selected="false" :single="true" @remove="playing=undefined" /></div>
      <div v-for="s in sessions" :key="s.id" class="archive-session"><span>{{props.cameras.find(c=>c.id===s.cameraId)?.name||s.cameraId}} · {{s.expiresAt?new Date(s.expiresAt).toLocaleString():tr('Live session','实时会话')}}</span><button :disabled="busy" @click="stopGb(s)">{{tr('Stop stream','停止视频')}}</button></div>
    </div>
  </template>
</section>
</template>
<style scoped>
.device-archive{padding:24px;overflow:auto;height:100%;color:var(--text);display:flex;flex-direction:column;gap:16px}.archive-heading{display:flex;align-items:center;justify-content:space-between;gap:16px}.archive-heading h1{font-size:22px;margin:0 0 6px}.archive-heading p,.archive-hint{color:var(--muted);line-height:1.6;font-size:13px}.archive-tabs{display:flex;gap:8px}.archive-tabs .active{background:var(--text);color:var(--bg)}.archive-card{border:1px solid var(--border);border-radius:10px;padding:20px;background:var(--panel)}.archive-card h2{font-size:16px;margin:0 0 16px}.archive-form{display:flex;flex-wrap:wrap;align-items:end;gap:12px;margin:10px 0}.archive-form label,.archive-card>label{display:flex;flex-direction:column;gap:7px;font-size:12px;min-width:170px;flex:1}.archive-form input,.archive-form select,.archive-card>label>select{width:100%;max-width:100%;min-height:38px}.archive-error{border:1px solid var(--border);padding:12px;color:#d96f69;border-radius:8px}.archive-video{width:100%;max-height:60vh;background:#050505;margin-top:14px}.archive-live{height:400px;max-height:60vh}.archive-table{overflow:auto}.archive-table table{width:100%;border-collapse:collapse}.archive-table th,.archive-table td{padding:10px;text-align:left;border-bottom:1px solid var(--border);font-size:12px}.archive-session{display:flex;gap:12px;justify-content:space-between;align-items:center;border-top:1px solid var(--border);padding:12px 0;font-size:12px}@media(max-width:650px){.device-archive{padding:12px}.archive-card{padding:14px}.archive-form label{min-width:100%;}.archive-session{align-items:start;flex-direction:column}}
</style>
