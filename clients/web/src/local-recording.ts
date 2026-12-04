import { reactive, ref } from 'vue';
import { t } from './i18n';
import { appendClip, beginClip, deleteClip, finishClip, listClips, loadClip, STALE_WRITE_MS, type StoredClip } from './local-clip-store';

type State = 'recording' | 'finalizing' | 'ready' | 'saved' | 'interrupted' | 'error';
type LocalWriter = { write(data: Blob): Promise<void>; close(): Promise<void>; abort(): Promise<void> };
type FilePicker = (options: {suggestedName: string; types: {description: string; accept: Record<string,string[]>}[]}) => Promise<{createWritable(): Promise<LocalWriter>}>;
export type LocalClip = {id: string; owner: string; camera: string; filename: string; state: State; bytes: number; startedAt: number;
  mode: 'library' | 'file'; persisted?: boolean; downloadRequested?: boolean; error?: string; reason?: string};
export type LocalSession = {clip: LocalClip; stop(reason?: string): void; done: Promise<void>};

export const localClips = reactive<LocalClip[]>([]);
export const localPanelOpen = ref(false);
export const directLocalFile = ref(localStorage.getItem('vision.localDirectFile')==='true');
export const localLibraryError = ref('');
export const localLibraryLoading = ref(false);
const sessions = new Map<string, LocalSession>();
let owner='';
let libraryGeneration=0;
// Bound outstanding writes, not the total duration/size of a finalized clip.
const WRITE_BACKLOG_LIMIT = 32 * 1024 * 1024;
const picker = () => (window as Window & {showSaveFilePicker?: FilePicker}).showSaveFilePicker;
export const supportsDirectFile = () => window.isSecureContext && typeof picker() === 'function';
export const supportsLocalRecording = () => !!owner && typeof MediaRecorder !== 'undefined' && typeof MediaStream !== 'undefined';
function id(){return Array.from(crypto.getRandomValues(new Uint8Array(16)),byte=>byte.toString(16).padStart(2,'0')).join('');}
export function setDirectLocalFile(value:boolean){
  directLocalFile.value=value;localStorage.setItem('vision.localDirectFile',String(value));
}
function fromStored(item:StoredClip):LocalClip{
  const state=item.state==='ready'?'ready':'interrupted';
  return {id:item.id,owner:item.owner,camera:item.camera,filename:item.filename,state,bytes:item.bytes,
    startedAt:item.startedAt,mode:'library',persisted:true,reason:item.reason};
}
export async function refreshLocalLibrary(){
  if(!owner)return;
  const currentOwner=owner,g=++libraryGeneration;
  localLibraryLoading.value=true;localLibraryError.value='';
  try{
    const saved=await listClips(currentOwner);
    if(g!==libraryGeneration||owner!==currentOwner)return;
    const active=localClips.filter(c=>c.owner===owner && (sessions.has(c.id)||!c.persisted||
      (c.state==='error'&&!saved.some(item=>item.id===c.id&&item.state!=='writing'))));
    const byId=new Map(localClips.map(c=>[c.id,c]));
    const activeIds=new Set(active.map(c=>c.id));
    const records=saved.filter(item=>!sessions.has(item.id) && !activeIds.has(item.id) &&
      (item.state!=='writing'||Date.now()-item.updatedAt>=STALE_WRITE_MS)).map(item=>{
      const clip=fromStored(item);clip.downloadRequested=byId.get(item.id)?.downloadRequested;return clip;
    });
    localClips.splice(0,localClips.length,...[...active,...records].sort((a,b)=>b.startedAt-a.startedAt));
  }catch{if(g===libraryGeneration&&owner===currentOwner)localLibraryError.value=t('localLibraryUnavailable');}
  finally{if(g===libraryGeneration)localLibraryLoading.value=false;}
}
export function setLocalOwner(value:string){
  if(value===owner)return;
  stopAllLocalClips();
  owner=value;libraryGeneration++;localClips.splice(0);localPanelOpen.value=false;
  localLibraryError.value='';localLibraryLoading.value=false;
  if(owner)void refreshLocalLibrary();
}
export function hasUnsavedLocalClips() {
  return [...sessions.values()].some(session=>session.clip.owner===owner);
}
export function stopAllLocalClips() { for (const session of sessions.values()) session.stop(t('localSourceEnded')); }
export function stopLocalClip(id: string) { sessions.get(id)?.stop(); }
export async function removeLocalClip(clip: LocalClip) {
  if (sessions.has(clip.id)||clip.owner!==owner) return;
  if(clip.persisted)await deleteClip(clip.id,clip.owner);
  const i=localClips.findIndex(c=>c.id===clip.id);
  if(i>=0)localClips.splice(i,1);
}
export async function readLocalClip(clip:LocalClip){
  if(clip.state!=='ready'||clip.owner!==owner)throw new Error(t('localRecordingFailed'));
  const blob=await loadClip(clip.id,clip.owner);
  if(clip.owner!==owner)throw new Error(t('localRecordingFailed'));
  return blob;
}
export async function downloadLocalClip(clip: LocalClip) {
  const blob=await readLocalClip(clip);
  const href=URL.createObjectURL(blob);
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
  const clipOwner=owner;
  let writer: LocalWriter | undefined;
  let input: ReturnType<typeof capture> | undefined;
  let clip: LocalClip | undefined;
  let persisted=false;
  let stop: (reason?: string)=>void=()=>{};
  const isCurrent=()=>!!clipOwner&&clipOwner===owner&&stillCurrent();
  try {
    if(!supportsLocalRecording() || !video.videoWidth || video.readyState<2)throw new Error(t('localRecordingUnsupported'));
    const mime=['video/mp4','video/webm;codecs=vp8','video/webm'].find(value=>MediaRecorder.isTypeSupported(value));
    if(!mime)throw new Error(t('localRecordingUnsupported'));
    const extension=mime.startsWith('video/mp4')?'.mp4':'.webm';
    const filename=(camera.replace(/[^\p{L}\p{N}_-]/gu,'_').slice(0,64)||'camera')+'_'+new Date().toISOString().replace(/[:.]/g,'-')+extension;
    const mode=directLocalFile.value && supportsDirectFile()?'file':'library';
    if(mode==='file'){
      const handle=await picker()!.call(window,{suggestedName:filename,types:[{description:'Video',accept:{[mime.split(';')[0]!]:[extension]}}]});
      if(!isCurrent())return;
      writer=await handle.createWritable();
    }
    if(!isCurrent()){if(writer)await writer.abort();return;}
    input=capture(video,()=>stop(t('localSourceEnded')));
    const recorder=new MediaRecorder(input.stream,{mimeType:mime});
    const current=reactive<LocalClip>({id:id(),owner:clipOwner,camera,filename,state:'recording',bytes:0,startedAt:Date.now(),mode});
    clip=current;
    if(mode==='library'){
      await beginClip({id:current.id,owner:clipOwner,camera,filename,mime:recorder.mimeType||mime,startedAt:current.startedAt,
        updatedAt:Date.now(),bytes:0,chunks:0,state:'writing'});
      persisted=true;current.persisted=true;
    }
    if(!isCurrent()){
      input.dispose();if(writer)await writer.abort();
      if(persisted){await finishClip(current.id,clipOwner,false);await deleteClip(current.id,clipOwner);}
      return;
    }
    let writes=Promise.resolve(),backlog=0,failed=false,finished=false,index=0;
    let resolveDone!:()=>void;
    const done=new Promise<void>(resolve=>{resolveDone=resolve;});
    const finish=async()=>{
      if(finished)return;finished=true;current.state='finalizing';input?.dispose();
      try{
        await writes;
        if(writer){
          if(failed || !current.bytes)throw new Error(t('localRecordingFailed'));
          await writer.close();current.state='saved';
        }else{
          const stored=await finishClip(current.id,clipOwner,!failed&&current.bytes>0,current.reason);
          current.bytes=stored.bytes;current.state=stored.state==='ready'?'ready':'interrupted';
          if(stored.state!=='ready')current.error=t('localRecordingFailed');
        }
      }catch{
        if(writer)await writer.abort().catch(()=>{});
        current.state='error';current.error=t('localRecordingFailed');
      }finally{
        sessions.delete(current.id);
        if(owner===clipOwner){localPanelOpen.value=true;void refreshLocalLibrary();}
        resolveDone();
      }
    };
    stop=(reason?:string)=>{
      if(reason && !current.reason)current.reason=reason;
      if(recorder.state!=='inactive'){current.state='finalizing';recorder.stop();}
    };
    recorder.ondataavailable=event=>{
      if(!event.data.size||failed)return;
      const data=event.data,chunkIndex=index++;
      backlog+=data.size;
      writes=writes.then(async()=>{
        if(failed)return;
        if(writer){await writer.write(data);current.bytes+=data.size;}
        else current.bytes=await appendClip(current.id,clipOwner,chunkIndex,data);
      }).catch(()=>{failed=true;stop(t('localRecordingFailed'));}).finally(()=>{backlog-=data.size;});
      if(backlog>WRITE_BACKLOG_LIMIT)stop(t('localSlowDisk'));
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
    if(persisted&&clip){await finishClip(clip.id,clipOwner,false).catch(()=>{});}
    if(error instanceof DOMException && error.name==='AbortError')return;
    if(owner!==clipOwner)return;
    const failedClip=clip||{id:id(),owner:clipOwner,camera,filename:'',state:'error' as State,bytes:0,startedAt:Date.now(),mode:'library' as const};
    failedClip.state='error';
    failedClip.error=error instanceof Error && error.message===t('localRecordingUnsupported')?error.message:t(failedClip.mode==='file'?'localRecordingFailed':'localLibraryUnavailable');
    localClips.unshift(failedClip);localPanelOpen.value=true;
  }
}
