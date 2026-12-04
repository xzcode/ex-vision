import { reactive, ref } from 'vue';
import { t } from './i18n';

type State = 'recording' | 'finalizing' | 'ready' | 'saved' | 'error';
type LocalWriter = { write(data: Blob): Promise<void>; close(): Promise<void>; abort(): Promise<void> };
type FilePicker = (options: {suggestedName: string; types: {description: string; accept: Record<string,string[]>}[]}) => Promise<{createWritable(): Promise<LocalWriter>}>;
export type LocalClip = {id: string; camera: string; filename: string; state: State; bytes: number; startedAt: number;
  mode: 'download' | 'file'; blob?: Blob; downloadRequested?: boolean; error?: string; reason?: string};
export type LocalSession = {clip: LocalClip; stop(reason?: string): void; done: Promise<void>};

export const localClips = reactive<LocalClip[]>([]);
export const localPanelOpen = ref(false);
export const directLocalFile = ref(false);
const sessions = new Map<string, LocalSession>();
let sequence = 0;
// Browser/WebView download fallback is a bounded short-clip buffer, not a 24/7 NVR.
const BUFFER_LIMIT = 128 * 1024 * 1024;
const WRITE_BACKLOG_LIMIT = 32 * 1024 * 1024;
const picker = () => (window as Window & {showSaveFilePicker?: FilePicker}).showSaveFilePicker;
export const supportsDirectFile = () => window.isSecureContext && typeof picker() === 'function';
export const supportsLocalRecording = () => typeof MediaRecorder !== 'undefined' && typeof MediaStream !== 'undefined';
const bufferedBytes = () => localClips.filter(c => c.mode === 'download' && c.state !== 'error').reduce((sum,c) => sum+c.bytes,0);
export function hasUnsavedLocalClips() {
  return localClips.some(c => c.state === 'recording' || c.state === 'finalizing' || (c.state === 'ready' && !c.downloadRequested));
}
export function clearFinishedLocalClips() {
  for(let i=localClips.length-1;i>=0;i--)if(!sessions.has(localClips[i]!.id))localClips.splice(i,1);
}
export function stopAllLocalClips() { for (const session of sessions.values()) session.stop(t('localSourceEnded')); }
export function stopLocalClip(id: string) { sessions.get(id)?.stop(); }
export function removeLocalClip(clip: LocalClip) {
  if (sessions.has(clip.id)) return;
  const i=localClips.findIndex(c=>c.id===clip.id);
  if(i>=0)localClips.splice(i,1);
}
export function downloadLocalClip(clip: LocalClip) {
  if (clip.state !== 'ready' || !clip.blob) return;
  const href=URL.createObjectURL(clip.blob);
  const anchor=document.createElement('a'); anchor.href=href; anchor.download=clip.filename;
  document.body.append(anchor); anchor.click(); anchor.remove();
  clip.downloadRequested=true; window.setTimeout(()=>URL.revokeObjectURL(href),60000);
}
window.addEventListener('beforeunload', event => {
  if(hasUnsavedLocalClips()){event.preventDefault();event.returnValue='';}
});

function capture(video: HTMLVideoElement, onLost: () => void): {stream: MediaStream; dispose(): void} {
  // Clone only the video track; stopping a local clip must never close the viewing session.
  const source=video.srcObject instanceof MediaStream ? video.srcObject.getVideoTracks().find(track=>track.readyState==='live') : undefined;
  if(source){const track=source.clone();return {stream:new MediaStream([track]),dispose:()=>track.stop()};}
  const captureElement=(video as HTMLVideoElement & {captureStream?:()=>MediaStream;mozCaptureStream?:()=>MediaStream});
  const fn=captureElement.captureStream || captureElement.mozCaptureStream;
  if(fn) {
    try {
      const stream=fn.call(video),track=stream.getVideoTracks().find(item=>item.readyState==='live');
      if(track)return {stream:new MediaStream([track]),dispose:()=>stream.getTracks().forEach(item=>item.stop())};
      stream.getTracks().forEach(item=>item.stop());
    } catch { /* Some native HLS implementations do not expose a capturable track. */ }
  }
  // Last resort for native HLS: capture the decoded picture only, never the screen or microphone.
  const canvas=document.createElement('canvas');
  canvas.width=video.videoWidth; canvas.height=video.videoHeight;
  const context=canvas.getContext('2d');
  if(!context || typeof canvas.captureStream!=='function')throw new Error(t('localRecordingUnsupported'));
  context.drawImage(video,0,0,canvas.width,canvas.height);
  const stream=canvas.captureStream(15);
  if(!stream.getVideoTracks().length)throw new Error(t('localRecordingUnsupported'));
  let stopped=false;
  const timer=window.setInterval(()=>{
    if(stopped)return;
    if(document.hidden || video.paused || video.readyState<2){onLost();return;}
    try{context.drawImage(video,0,0,canvas.width,canvas.height);}catch{onLost();}
  },66);
  return {stream,dispose:()=>{stopped=true;clearInterval(timer);stream.getTracks().forEach(track=>track.stop());}};
}

export async function startLocalClip(video: HTMLVideoElement, camera: string, stillCurrent: () => boolean): Promise<LocalSession | undefined> {
  let writer: LocalWriter | undefined;
  let input: ReturnType<typeof capture> | undefined;
  let clip: LocalClip | undefined;
  let stop: (reason?: string)=>void=()=>{};
  try {
    if(!supportsLocalRecording() || !video.videoWidth || video.readyState<2)throw new Error(t('localRecordingUnsupported'));
    const mime=['video/mp4','video/webm;codecs=vp8','video/webm'].find(value=>MediaRecorder.isTypeSupported(value));
    if(!mime)throw new Error(t('localRecordingUnsupported'));
    const extension=mime.startsWith('video/mp4')?'.mp4':'.webm';
    const filename=(camera.replace(/[^\p{L}\p{N}_-]/gu,'_').slice(0,64)||'camera')+'_'+new Date().toISOString().replace(/[:.]/g,'-')+extension;
    const mode=directLocalFile.value && supportsDirectFile()?'file':'download';
    if(mode==='file'){
      const handle=await picker()!.call(window,{suggestedName:filename,types:[{description:'Video',accept:{[mime.split(';')[0]!]:[extension]}}]});
      if(!stillCurrent())return;
      writer=await handle.createWritable();
    } else if(bufferedBytes()>=BUFFER_LIMIT)throw new Error(t('localBufferFull'));
    if(!stillCurrent()){if(writer)await writer.abort();return;}
    input=capture(video,()=>stop(t('localSourceEnded')));
    const recorder=new MediaRecorder(input.stream,{mimeType:mime});
    const current=reactive<LocalClip>({id:String(++sequence),camera,filename,state:'recording',bytes:0,startedAt:Date.now(),mode});
    clip=current;
    let chunks:Blob[]=[];
    let writes=Promise.resolve(),backlog=0,failed=false,finished=false;
    let resolveDone!:()=>void;
    const done=new Promise<void>(resolve=>{resolveDone=resolve;});
    const finish=async()=>{
      if(finished)return;finished=true;current.state='finalizing';input?.dispose();
      try{
        await writes;
        if(failed || !current.bytes)throw new Error(t('localRecordingFailed'));
        if(writer){await writer.close();current.state='saved';}
        else{current.blob=new Blob(chunks,{type:recorder.mimeType||mime});current.state='ready';}
      }catch{
        if(writer)await writer.abort().catch(()=>{});
        current.state='error';current.error=t('localRecordingFailed');
      }finally{
        chunks=[];sessions.delete(current.id);localPanelOpen.value=true;resolveDone();
      }
    };
    stop=(reason?:string)=>{
      if(reason && !current.reason)current.reason=reason;
      if(recorder.state!=='inactive'){current.state='finalizing';recorder.stop();}
    };
    recorder.ondataavailable=event=>{
      if(!event.data.size)return;
      current.bytes+=event.data.size;
      if(writer){
        backlog+=event.data.size;
        const data=event.data;
        writes=writes.then(async()=>{
          if(!failed)await writer!.write(data);
        }).catch(()=>{failed=true;stop(t('localRecordingFailed'));}).finally(()=>{backlog-=data.size;});
        if(backlog>WRITE_BACKLOG_LIMIT)stop(t('localSlowDisk'));
      }else{
        chunks.push(event.data);
        if(bufferedBytes()>=BUFFER_LIMIT)stop(t('localBufferFull'));
      }
    };
    recorder.onerror=()=>{failed=true;stop(t('localRecordingFailed'));};
    recorder.onstop=()=>{void finish();};
    for(const track of input.stream.getVideoTracks())track.addEventListener('ended',()=>stop(t('localSourceEnded')),{once:true});
    const session={clip:current,stop,done};
    recorder.start(1000);
    sessions.set(current.id,session);localClips.unshift(current);
    return session;
  }catch(error){
    input?.dispose();if(writer)await writer.abort().catch(()=>{});
    if(error instanceof DOMException && error.name==='AbortError')return;
    const failedClip=clip||{id:String(++sequence),camera,filename:'',state:'error' as State,bytes:0,startedAt:Date.now(),mode:'download' as const};
    failedClip.state='error';
    failedClip.error=error instanceof Error && [t('localRecordingUnsupported'),t('localBufferFull')].includes(error.message)?error.message:t('localRecordingFailed');
    localClips.unshift(failedClip);localPanelOpen.value=true;
  }
}
