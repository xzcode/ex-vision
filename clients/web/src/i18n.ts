import { computed, ref, watch } from 'vue';
const en = {
  talk:'Two-way audio',startTalk:'Start microphone',stopTalk:'Stop microphone',talkActive:'Microphone transmitting',talkNegotiating:'Requesting microphone and negotiating the camera audio channel…',talkSecureContext:'Microphone access requires HTTPS or localhost and AudioWorklet support.',talkProtocolHint:'Talk uses the configured main RTSP stream. ONVIF G.711/TCP cameras may connect; each session lasts up to 25 seconds. Use the video speaker for listening.',talkEnded:'The talk session ended. Start again to continue.',streamLost:'Video stream lost',streamRecovered:'Video stream recovered',alarmCameraRequired:'Select an enabled camera.', streamAlarmHint:'Connection monitoring keeps the main stream connected even without viewers. Motion/tamper require ONVIF; RTSP-only cameras can monitor connection.',alarms:'Alarms', alarmRules:'Event rules', alarmHistory:'Event history', motionAlarm:'Motion detected', tamperAlarm:'Tamper detected', eventUnreachable:'Event monitoring unavailable', eventRecovered:'Event monitoring recovered', acknowledge:'Acknowledge', acknowledged:'Acknowledged', unacknowledged:'Unacknowledged', allEvents:'All events', noAlarms:'No matching alarms', eventHealth:'Event monitoring', eventActive:'Active', eventIdle:'Not started', eventError:'Unavailable', eventDisabled:'Disabled', cooldown:'Cooldown (seconds)', motionRule:'Motion detection', tamperRule:'Tamper detection', connectionRule:'Video stream & event connection', enableEvents:'Enable event monitoring', eventRuleHint:'Requires an ONVIF event service. Monitoring health is not the same as live video connectivity.', eventSource:'Event source', eventTime:'Event time', receivedTime:'Received', openRecording:'Review recording', nextPage:'Next', previousPage:'Previous', deviceControl:'Device control', inspectDevice:'Read device capabilities', onvifRequired:'Select an enabled camera with an ONVIF device URL.', ptz:'PTZ control', ptzUnavailable:'The selected media profile does not advertise PTZ.', speedControl:'Movement speed', panLeft:'Pan left', panRight:'Pan right', tiltUp:'Tilt up', tiltDown:'Tilt down', stopMove:'Stop movement', opticalZoomIn:'Optical zoom in', opticalZoomOut:'Optical zoom out', presets:'Presets', presetName:'New preset name', goPreset:'Go to preset', savePreset:'Save current position', removePreset:'Remove preset', audioInput:'Camera microphone', audioOutput:'Camera audio output', capabilityAdvertised:'Advertised', capabilityMissing:'Not advertised', audioListenHint:'Use the speaker control on the video tile to listen to a supported audio track.', talkUnavailable:'Two-way talk is not available in this build.', eventService:'ONVIF events',
  live:'Live view', playback:'Playback', devices:'Devices', exports:'Exports', settings:'Settings', storage:'Storage',
  addCamera:'Add camera', editCamera:'Edit camera', search:'Search cameras…', allCameras:'All cameras', noCameras:'No cameras yet',
  addFirst:'Connect your first camera', addFirstHint:'Add an RTSP stream or discover ONVIF devices on your local network.',
  online:'Online', offline:'Offline', connecting:'Connecting', disabled:'Disabled', unknown:'Unknown', recording:'Recording',
  cameras:'Cameras', camera:'Camera', name:'Name', group:'Group', username:'Username', password:'Password',
  passwordKeep:'Leave blank to keep saved password', rtspUrl:'Main stream RTSP URL', subStreamUrl:'Substream RTSP URL',
  onvifUrl:'ONVIF service URL', timezone:'Schedule timezone', enabled:'Enabled', recordingMode:'Recording mode',
  continuous:'Continuous', scheduled:'Scheduled', off:'Off', retentionDays:'Keep recordings (days)', scheduleStart:'Start time', scheduleEnd:'End time',
  scheduleDays:'Recording days', scheduleNote:'An end time earlier than the start runs overnight. Equal times cover the whole selected day.',
  monday:'Mon', tuesday:'Tue', wednesday:'Wed', thursday:'Thu', friday:'Fri', saturday:'Sat', sunday:'Sun',
  save:'Save', cancel:'Cancel', close:'Close', remove:'Remove', edit:'Edit', actions:'Actions', saved:'Saved',
  removeCamera:'Remove this camera?', removeCameraHint:'Live streaming and new recording will stop. Existing recordings follow their retention policy.',
  deleteConfirm:'Remove', error:'Something went wrong', retry:'Retry', refresh:'Refresh', loading:'Loading…', working:'Working…',
  discover:'Discover ONVIF', discovering:'Discovering local network…', discoveryHint:'Discovery runs on the server’s network. Devices on another subnet can be added by URL.',
  noDiscovery:'No ONVIF devices answered. Enter the device’s ONVIF service URL manually.', profiles:'Read profiles', useProfile:'Use as main stream', useSubProfile:'Use as substream',
  discovery:'Device discovery', manufacturer:'Manufacturer', model:'Model', profile:'Profile', optional:'Optional',
  import:'Import JSON', importHint:'Import an array of camera objects or an object containing a cameras array. Credentials are never included in the template.',
  downloadTemplate:'Download template', imported:'Imported cameras', importErrors:'Rows requiring attention', chooseFile:'Choose JSON file',
  grid:'Grid', clearLayout:'Clear view', rotate:'Rotate', rotating:'Rotating', newWindow:'New window', fullscreen:'Fullscreen', exitFullscreen:'Exit fullscreen',
  dropCamera:'Drop a camera here', selectCamera:'Select a camera from the sidebar', mainStream:'Main', subStream:'Sub', autoStream:'Auto',
  mute:'Mute', unmute:'Unmute', snapshot:'Snapshot', zoomIn:'Zoom in', zoomOut:'Zoom out', reconnect:'Reconnect', removeTile:'Remove from view',
  unavailable:'Stream unavailable', browserUnsupported:'This browser cannot play this stream. Try an H.264 substream or a compatible browser.',
  streamHint:'Grid views use a configured substream to reduce bandwidth. Main stream is used when no substream exists.',
  noMedia:'Media service is not connected', liveTransport:'Transport', day:'Date', start:'Start', end:'End',
  selectPlayback:'Choose cameras to review', noRecordings:'No recordings in this time range', recordingTimeline:'Recording timeline',
  localTime:'Times shown in your local timezone', play:'Play', pause:'Pause', speed:'Speed', synchronize:'Synchronize',
  exportClip:'Export clip', createExport:'Create export', exportRange:'Export time range', exportHint:'Choose a camera and a time range. The export is created on the server.',
  exportQueued:'Export queued. Progress is available in Exports.', segment:'Segment', duration:'Duration', noCoverage:'No recording at this time',
  queued:'Queued', running:'Processing', completed:'Ready', failed:'Failed', download:'Download', created:'Created', progress:'Progress',
  noExports:'No exports yet', noExportsHint:'Choose a time range in Playback to create an MP4 clip.', removeExport:'Delete this export and its file?',
  totalCapacity:'Total capacity', availableSpace:'Available space', recordingsSize:'Recording files', reserveSpace:'Free-space reserve (%)',
  retentionEnabled:'Automatic retention cleanup', retentionHint:'Old segments are removed according to each camera’s retention policy. The free-space reserve protects ongoing recording.',
  storagePools:'Storage pools', path:'Server path', available:'Available', unavailablePool:'Unavailable', storageWarning:'Storage warning',
  appearance:'Appearance', theme:'Theme', black:'Black', grey:'Grey', white:'White', softWhite:'Soft white',
  language:'Language', systemLanguage:'Follow system', english:'English', chinese:'简体中文', supportedLanguages:'English and Simplified Chinese are available in this release.',
  server:'Server', version:'Version', mediaEngine:'Media engine', connection:'Connection', connected:'Connected', disconnected:'Disconnected',
  signIn:'Sign in', signOut:'Sign out', welcome:'Your cameras. Your control.', loginHint:'Sign in to your EX Vision server.',
  setup:'Set up EX Vision', setupHint:'Create the administrator account for this server.', setupToken:'Setup token', setupTokenHint:'Use the bootstrap token from your server’s setup-token file or configured environment.',
  confirmPassword:'Confirm password', passwordLength:'Use at least 12 characters.', passwordMismatch:'The passwords do not match.', createAccount:'Create administrator',
  secureLocal:'Private video management', serverUnavailable:'Cannot reach the server', checkConnection:'Check that EX Vision Server is running, then try again.',
  activeCameras:'Cameras online', recordingCameras:'Recording', overview:'Overview', copy:'Copy', copied:'Copied', details:'Details',
  notifications:'Status', emptyCell:'Empty view', schedule:'Schedule', allDays:'Every day', videoError:'The recording could not be played in this browser.',
  segmentCount:'segments', exportDurationError:'The end time must be after the start time.', noSelectedCamera:'Select a camera first.',
  about:'EX Vision · Private video management', removeCredentials:'Put credentials in the username and password fields, not the URL.',
  until:'to', now:'Now', previousDay:'Previous day', nextDay:'Next day', darkroom:'Monitoring workspace', noStatus:'Status unavailable',
  keyboardHint:'Click a camera to open it. Drag to choose its position.', resetZoom:'Reset zoom', quality:'Quality',
};
type Key = keyof typeof en;
const zh: Record<Key, string> = {
  talk:'双向语音',startTalk:'开启麦克风',stopTalk:'停止对讲',talkActive:'麦克风正在传输',talkNegotiating:'正在请求麦克风权限并协商摄像头音频通道…',talkSecureContext:'麦克风需要 HTTPS 或 localhost，并且浏览器须支持 AudioWorklet。',talkProtocolHint:'使用摄像头主 RTSP 码流，支持 ONVIF G.711/TCP 回传的设备可建立对讲；单次最长 25 秒。监听请开启视频声音。',talkEnded:'对讲会话已结束，需要继续时请重新开启。',streamLost:'视频断流',streamRecovered:'视频恢复',alarmCameraRequired:'请选择已启用的摄像头。',streamAlarmHint:'连接监控会保持主码流在线，即使无人观看。移动与遮挡需 ONVIF；纯 RTSP 摄像头可启用连接监控。',alarms:'报警中心',alarmRules:'事件规则',alarmHistory:'报警记录',motionAlarm:'移动侦测',tamperAlarm:'遮挡侦测',eventUnreachable:'事件监控不可用',eventRecovered:'事件监控已恢复',acknowledge:'确认报警',acknowledged:'已确认',unacknowledged:'未确认',allEvents:'全部事件',noAlarms:'暂无符合条件的报警',eventHealth:'事件监控',eventActive:'运行中',eventIdle:'尚未启动',eventError:'不可用',eventDisabled:'已停用',cooldown:'重复报警间隔（秒）',motionRule:'移动侦测',tamperRule:'遮挡侦测',connectionRule:'视频与事件连接',enableEvents:'启用事件监控',eventRuleHint:'需要设备支持 ONVIF 事件服务。事件订阅状态不等于实时视频连接状态。',eventSource:'事件来源',eventTime:'事件时间',receivedTime:'接收时间',openRecording:'查看录像',nextPage:'下一页',previousPage:'上一页',deviceControl:'设备控制',inspectDevice:'读取设备能力',onvifRequired:'请选择启用且已配置 ONVIF 地址的摄像头。',ptz:'云台控制',ptzUnavailable:'当前视频配置未声明云台控制能力。',speedControl:'移动速度',panLeft:'向左',panRight:'向右',tiltUp:'向上',tiltDown:'向下',stopMove:'停止移动',opticalZoomIn:'光学放大',opticalZoomOut:'光学缩小',presets:'预置点',presetName:'新预置点名称',goPreset:'转到预置点',savePreset:'保存当前位置',removePreset:'删除预置点',audioInput:'摄像头麦克风',audioOutput:'摄像头扬声器',capabilityAdvertised:'设备已声明',capabilityMissing:'设备未声明',audioListenHint:'使用视频格的扬声器按钮监听受支持的音频轨道。',talkUnavailable:'此构建暂不支持双向对讲。',eventService:'ONVIF 事件',
  live:'实时监控',playback:'录像回放',devices:'设备管理',exports:'导出任务',settings:'系统设置',storage:'录像存储',
  addCamera:'添加摄像头',editCamera:'编辑摄像头',search:'搜索摄像头…',allCameras:'全部摄像头',noCameras:'尚未添加摄像头',
  addFirst:'连接第一台摄像头',addFirstHint:'添加 RTSP 地址，或发现局域网内的 ONVIF 设备。',online:'在线',offline:'离线',connecting:'连接中',disabled:'已停用',unknown:'未知',recording:'录像中',
  cameras:'摄像头',camera:'摄像头',name:'名称',group:'分组',username:'用户名',password:'密码',passwordKeep:'留空保留已保存的密码',rtspUrl:'主码流 RTSP 地址',subStreamUrl:'子码流 RTSP 地址',
  onvifUrl:'ONVIF 服务地址',timezone:'录像计划时区',enabled:'启用',recordingMode:'录像模式',continuous:'连续录像',scheduled:'定时录像',off:'关闭',retentionDays:'录像保留天数',scheduleStart:'开始时间',scheduleEnd:'结束时间',
  scheduleDays:'录像日期',scheduleNote:'结束早于开始时，计划跨越午夜；开始和结束相同时，覆盖所选日期全天。',monday:'一',tuesday:'二',wednesday:'三',thursday:'四',friday:'五',saturday:'六',sunday:'日',
  save:'保存',cancel:'取消',close:'关闭',remove:'删除',edit:'编辑',actions:'操作',saved:'已保存',removeCamera:'删除这台摄像头？',removeCameraHint:'实时视频和新录像将停止。已有录像按保留策略处理。',deleteConfirm:'确认删除',
  error:'操作失败',retry:'重试',refresh:'刷新',loading:'加载中…',working:'处理中…',discover:'发现 ONVIF 设备',discovering:'正在搜索局域网…',discoveryHint:'设备发现使用服务器所在网络。其他子网的设备可手动输入地址。',
  noDiscovery:'没有收到 ONVIF 设备响应，请手动输入设备的 ONVIF 服务地址。',profiles:'读取视频配置',useProfile:'用作主码流',useSubProfile:'用作子码流',discovery:'设备发现',manufacturer:'厂商',model:'型号',profile:'视频配置',optional:'可选',
  import:'导入 JSON',importHint:'导入摄像头对象数组，或包含 cameras 数组的对象。模板中不包含任何真实凭据。',downloadTemplate:'下载模板',imported:'已导入摄像头',importErrors:'需要处理的行',chooseFile:'选择 JSON 文件',
  grid:'分屏',clearLayout:'清空画面',rotate:'轮巡',rotating:'轮巡中',newWindow:'新窗口',fullscreen:'全屏',exitFullscreen:'退出全屏',dropCamera:'拖入摄像头',selectCamera:'从左侧选择摄像头',mainStream:'主码流',subStream:'子码流',autoStream:'自动',
  mute:'静音',unmute:'开启声音',snapshot:'截图',zoomIn:'放大',zoomOut:'缩小',reconnect:'重新连接',removeTile:'移出画面',unavailable:'视频暂不可用',browserUnsupported:'当前浏览器无法播放此编码，请尝试 H.264 子码流或兼容浏览器。',
  streamHint:'多分屏优先使用已配置的子码流以减少带宽；未配置时使用主码流。',noMedia:'媒体服务未连接',liveTransport:'播放方式',day:'日期',start:'开始',end:'结束',selectPlayback:'选择要回放的摄像头',noRecordings:'该时间段没有录像',recordingTimeline:'录像时间轴',
  localTime:'时间以当前设备所在时区显示',play:'播放',pause:'暂停',speed:'速度',synchronize:'同步回放',exportClip:'导出片段',createExport:'创建导出',exportRange:'导出时间段',exportHint:'选择摄像头和时间范围，服务器将生成录像文件。',exportQueued:'导出任务已创建，可在导出任务中查看进度。',
  segment:'片段',duration:'时长',noCoverage:'当前时间没有录像',queued:'等待中',running:'处理中',completed:'已完成',failed:'失败',download:'下载',created:'创建时间',progress:'进度',noExports:'暂无导出任务',noExportsHint:'在录像回放中选择时间段以导出 MP4 片段。',removeExport:'删除该导出任务及其文件？',
  totalCapacity:'总容量',availableSpace:'可用空间',recordingsSize:'录像文件',reserveSpace:'空闲空间预留（%）',retentionEnabled:'自动清理过期录像',retentionHint:'旧片段根据每台摄像头的保留策略清理。预留可用空间可保护持续录像。',storagePools:'存储池',path:'服务器路径',available:'可用',unavailablePool:'不可用',storageWarning:'存储警告',
  appearance:'界面外观',theme:'主题',black:'纯黑',grey:'灰色',white:'白色',softWhite:'柔和白',language:'语言',systemLanguage:'跟随系统',english:'English',chinese:'简体中文',supportedLanguages:'此版本提供英文和简体中文。',server:'服务器',version:'版本',mediaEngine:'媒体引擎',connection:'连接状态',connected:'已连接',disconnected:'未连接',
  signIn:'登录',signOut:'退出登录',welcome:'掌握每一处现场。',loginHint:'登录你的 EX Vision 服务器。',setup:'设置 EX Vision',setupHint:'为这台服务器创建管理员账户。',setupToken:'初始化令牌',setupTokenHint:'填写服务器 setup-token 文件中的令牌，或部署时配置的初始化令牌。',confirmPassword:'确认密码',passwordLength:'请使用至少 12 个字符。',passwordMismatch:'两次输入的密码不一致。',createAccount:'创建管理员',
  secureLocal:'私有视频管理平台',serverUnavailable:'无法连接服务器',checkConnection:'请确认 EX Vision Server 已启动，然后重试。',activeCameras:'在线摄像头',recordingCameras:'正在录像',overview:'概览',copy:'复制',copied:'已复制',details:'详情',notifications:'状态',emptyCell:'空画面',schedule:'录像计划',allDays:'每天',videoError:'当前浏览器无法播放该录像。',segmentCount:'个片段',exportDurationError:'结束时间必须晚于开始时间。',noSelectedCamera:'请先选择摄像头。',about:'EX Vision · 私有视频管理平台',removeCredentials:'请在用户名和密码栏填写凭据，不要放在 URL 中。',until:'至',now:'现在',previousDay:'前一天',nextDay:'后一天',darkroom:'监控工作台',noStatus:'状态不可用',keyboardHint:'点击摄像头打开画面，也可拖入指定位置。',resetZoom:'重置缩放',quality:'画质',
};
export type Language = 'system' | 'en' | 'zh-CN';
export type Theme = 'black' | 'grey' | 'white' | 'soft-white';
export const language = ref<Language>((localStorage.getItem('vision.language') as Language) || 'system');
export const theme = ref<Theme>((localStorage.getItem('vision.theme') as Theme) || 'grey');
export const currentLocale = computed(() => language.value === 'system' ? (navigator.language.startsWith('zh') ? 'zh-CN' : 'en') : language.value);
export function t(key: Key) {return currentLocale.value === 'zh-CN' ? zh[key] : en[key];}
watch(language, value => localStorage.setItem('vision.language', value));
watch(theme, value => {document.documentElement.dataset.theme = value; localStorage.setItem('vision.theme', value);}, {immediate: true});
watch(currentLocale, value => {document.documentElement.lang = value;}, {immediate: true});
export function stateLabel(status: string) {const key = status.toLowerCase() as Key; return key in en ? t(key) : status;}
