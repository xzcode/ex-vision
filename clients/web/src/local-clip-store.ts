// Client-only recording library. Each media chunk and its byte count commit atomically.
// No network transport and no dependence on the server recording/archive API.
export type StoredClip = {
  id: string; owner: string; camera: string; filename: string; mime: string;
  startedAt: number; updatedAt: number; bytes: number; chunks: number;
  state: 'writing' | 'ready' | 'interrupted'; reason?: string;
};
type Chunk = {clipId: string; index: number; data: Blob};
let database: Promise<IDBDatabase> | undefined;
export const STALE_WRITE_MS = 5 * 60 * 1000;

function request<T>(value: IDBRequest<T>): Promise<T> {
  return new Promise((resolve,reject)=>{
    value.onsuccess=()=>resolve(value.result);
    value.onerror=()=>reject(value.error || new Error('Local storage request failed'));
  });
}
function open(): Promise<IDBDatabase> {
  if(database)return database;
  database=new Promise<IDBDatabase>((resolve,reject)=>{
    if(!window.indexedDB){reject(new Error('IndexedDB unavailable'));return;}
    const opening=indexedDB.open('ex-vision-local-recordings',1);
    opening.onupgradeneeded=()=>{
      const db=opening.result;
      const clips=db.createObjectStore('clips',{keyPath:'id'});
      clips.createIndex('owner','owner');
      db.createObjectStore('chunks',{keyPath:['clipId','index']});
    };
    opening.onerror=()=>reject(opening.error || new Error('Cannot open recording library'));
    opening.onblocked=()=>reject(new Error('Recording library is busy'));
    opening.onsuccess=()=>{
      const db=opening.result;
      db.onversionchange=()=>{db.close();database=undefined;};
      resolve(db);
    };
  }).catch(error=>{database=undefined;throw error;});
  return database;
}
async function transact<T>(names:string[],mode:IDBTransactionMode,fn:(tx:IDBTransaction)=>Promise<T>):Promise<T>{
  const db=await open();
  const tx=db.transaction(names,mode);
  const done=new Promise<void>((resolve,reject)=>{
    tx.oncomplete=()=>resolve();
    tx.onabort=()=>reject(tx.error || new Error('Local storage transaction aborted'));
    tx.onerror=()=>reject(tx.error || new Error('Local storage transaction failed'));
  });
  // Observe transaction errors even if an individual request rejects first.
  void done.catch(()=>{});
  try{const result=await fn(tx);await done;return result;}
  catch(error){try{tx.abort();}catch{}await done.catch(()=>{});throw error;}
}
function chunkRange(id:string){return IDBKeyRange.bound([id,0],[id,Number.MAX_SAFE_INTEGER]);}
async function owned(tx:IDBTransaction,id:string,owner:string):Promise<StoredClip>{
  const clip=await request(tx.objectStore('clips').get(id)) as StoredClip|undefined;
  if(!clip || clip.owner!==owner)throw new Error('Local recording no longer exists');
  return clip;
}
export async function beginClip(clip:StoredClip){
  await transact(['clips'],'readwrite',async tx=>{await request(tx.objectStore('clips').add(clip));});
}
export async function appendClip(id:string,owner:string,index:number,data:Blob){
  return transact(['clips','chunks'],'readwrite',async tx=>{
    const clip=await owned(tx,id,owner);
    if(clip.state!=='writing'||clip.chunks!==index)throw new Error('Recording chunk sequence changed');
    await request(tx.objectStore('chunks').add({clipId:id,index,data} satisfies Chunk));
    clip.bytes+=data.size;clip.chunks++;clip.updatedAt=Date.now();
    await request(tx.objectStore('clips').put(clip));
    return clip.bytes;
  });
}
export async function finishClip(id:string,owner:string,ready:boolean,reason?:string){
  return transact(['clips'],'readwrite',async tx=>{
    const clip=await owned(tx,id,owner);
    if(clip.state!=='writing')throw new Error('Recording already finalized');
    clip.state=ready&&clip.bytes>0&&clip.chunks>0?'ready':'interrupted';
    clip.reason=reason;clip.updatedAt=Date.now();
    await request(tx.objectStore('clips').put(clip));
    return clip;
  });
}
export async function listClips(owner:string){
  return transact(['clips'],'readonly',async tx=>
    await request(tx.objectStore('clips').index('owner').getAll(owner)) as StoredClip[]);
}
export async function loadClip(id:string,owner:string):Promise<Blob>{
  return transact(['clips','chunks'],'readonly',async tx=>{
    const clip=await owned(tx,id,owner);
    if(clip.state!=='ready')throw new Error('Recording was not finalized');
    const chunks=await request(tx.objectStore('chunks').getAll(chunkRange(id))) as Chunk[];
    if(chunks.length!==clip.chunks || chunks.some((chunk,index)=>chunk.index!==index) ||
      chunks.reduce((bytes,chunk)=>bytes+chunk.data.size,0)!==clip.bytes)throw new Error('Recording data is incomplete');
    return new Blob(chunks.map(chunk=>chunk.data),{type:clip.mime});
  });
}
export async function deleteClip(id:string,owner:string){
  await transact(['clips','chunks'],'readwrite',async tx=>{
    const clip=await owned(tx,id,owner);
    if(clip.state==='writing' && Date.now()-clip.updatedAt<STALE_WRITE_MS)throw new Error('Recording may still be active in another window');
    await request(tx.objectStore('chunks').delete(chunkRange(id)));
    await request(tx.objectStore('clips').delete(id));
  });
}
