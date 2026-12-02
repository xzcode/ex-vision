<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import type { Camera, StreamState } from '../types';
import { t } from '../i18n';
import Icon from './Icon.vue'; import LiveTile from './LiveTile.vue'; import DeviceControlPanel from './DeviceControlPanel.vue';
const props=defineProps<{cameras:Camera[]; statuses:Record<string,StreamState>}>();
const emit=defineEmits<{add:[]}>();
const counts=[1,4,9,16,25,36,64];
const grid=ref(Number(localStorage.getItem('vision.grid'))||(window.matchMedia('(max-width:600px)').matches?1:4)); if(!counts.includes(grid.value)) grid.value=4;
const selected=ref(0); const controlOpen=ref(false); const query=ref(''); const rotating=ref(false); const workspace=ref<HTMLElement>();
const sidebarWidth=ref(Number(localStorage.getItem('vision.sidebarWidth'))||246);
const assignments=ref<string[]>([]);
try {const saved=JSON.parse(localStorage.getItem('vision.layout')||'[]'); if(Array.isArray(saved)) assignments.value=saved.filter(id=>typeof id==='string');} catch{}
const cameraMap=computed(()=>new Map(props.cameras.map(camera=>[camera.id,camera])));
const filtered=computed(()=>props.cameras.filter(camera=>`${camera.name} ${camera.groupName} ${camera.rtspUrl}`.toLowerCase().includes(query.value.toLowerCase())));
const groups=computed(()=>[...new Set(filtered.value.map(camera=>camera.groupName||'Default'))]);
const onlineCount=computed(()=>props.cameras.filter(camera=>props.statuses[camera.id]?.status==='ONLINE').length);
const columns=computed(()=>Math.sqrt(grid.value));
let rotationTimer:number|undefined;
function assign(id:string,index=selected.value) {if(!cameraMap.value.has(id))return; assignments.value[index]=id; selected.value=Math.min(index+1,grid.value-1);}
function drag(event:DragEvent,id:string){event.dataTransfer?.setData('text/camera-id',id); if(event.dataTransfer)event.dataTransfer.effectAllowed='copy';}
function rotate(){if(!props.cameras.length)return; const current=props.cameras.findIndex(camera=>camera.id===assignments.value[0]); for(let i=0;i<grid.value;i++) assignments.value[i]=props.cameras[(current+grid.value+i)%props.cameras.length]!.id;}
function resize(event:PointerEvent){const start=event.clientX; const width=sidebarWidth.value; const move=(e:PointerEvent)=>{sidebarWidth.value=Math.min(430,Math.max(180,width+e.clientX-start));}; const stop=()=>{document.removeEventListener('pointermove',move);document.removeEventListener('pointerup',stop);localStorage.setItem('vision.sidebarWidth',String(sidebarWidth.value));}; document.addEventListener('pointermove',move);document.addEventListener('pointerup',stop,{once:true});}
function fullscreen(){if(document.fullscreenElement)void document.exitFullscreen();else void workspace.value?.requestFullscreen();}
function hostname(raw:string){try{return new URL(raw).hostname;}catch{return '';}}
function newWindow(){window.open(location.href,'_blank','noopener');}
watch(assignments,value=>localStorage.setItem('vision.layout',JSON.stringify(value)),{deep:true});
watch(grid,value=>{localStorage.setItem('vision.grid',String(value));selected.value=Math.min(selected.value,value-1);});
watch(rotating,value=>{clearInterval(rotationTimer);if(value)rotationTimer=window.setInterval(rotate,15000);});
onBeforeUnmount(()=>clearInterval(rotationTimer));
</script>
<template>
  <div class="live-layout">
    <aside class="camera-sidebar" :style="{width:`${sidebarWidth}px`}">
      <div class="sidebar-title"><h2>{{t('cameras')}}</h2><span>{{onlineCount}} / {{cameras.length}}</span><button class="icon-button" :title="t('addCamera')" @click="emit('add')"><Icon name="plus"/></button></div>
      <div class="search-field"><Icon name="search" :size="16"/><input v-model="query" :placeholder="t('search')" :aria-label="t('search')"/></div>
      <div class="camera-list">
        <div v-for="group in groups" :key="group" class="camera-group"><h3><Icon name="down" :size="13"/>{{group}}<span>{{filtered.filter(camera=>camera.groupName===group || (!camera.groupName && group==='Default')).length}}</span></h3>
          <button v-for="camera in filtered.filter(camera=>(camera.groupName||'Default')===group)" :key="camera.id" class="camera-row" :class="{placed:assignments.slice(0,grid).includes(camera.id)}" draggable="true" @dragstart="drag($event,camera.id)" @click="$event.detail<2 && assign(camera.id)">
            <Icon name="camera" :size="17"/><span class="camera-name">{{camera.name}}<small>{{hostname(camera.rtspUrl)}}</small></span><span class="dot" :class="statuses[camera.id]?.status==='ONLINE'?'online':camera.enabled?'offline':'disabled'"></span>
          </button>
        </div>
        <div v-if="!cameras.length" class="sidebar-empty"><Icon name="camera" :size="34"/><p>{{t('noCameras')}}</p><button class="small primary" @click="emit('add')">{{t('addCamera')}}</button></div>
      </div>
      <div class="sidebar-foot"><Icon name="info" :size="15"/><p>{{t('keyboardHint')}}</p></div>
    </aside>
    <div class="resize-handle" @pointerdown.prevent="resize" role="separator" aria-orientation="vertical" :aria-label="t('cameras')"></div>
    <section class="monitoring" ref="workspace">
      <div class="workspace-toolbar"><div><span class="eyebrow">{{t('darkroom')}}</span><h1>{{t('live')}}</h1></div><span class="spacer"></span>
        <button class="subtle small" :class="{active:rotating}" @click="rotating=!rotating" :disabled="!cameras.length"><Icon name="refresh" :size="15"/>{{rotating?t('rotating'):t('rotate')}}</button>
        <button class="subtle small" :class="{active:controlOpen}" :title="t('deviceControl')" @click="controlOpen=!controlOpen"><Icon name="control" :size="16"/><span>{{t('deviceControl')}}</span></button>
        <button class="icon-button" :title="t('newWindow')" @click="newWindow"><Icon name="window"/></button>
        <button class="icon-button" :title="t('fullscreen')" @click="fullscreen"><Icon name="fullscreen"/></button>
      </div>
      <div class="camera-grid" :class="{dense:grid>=16}" :style="{gridTemplateColumns:`repeat(${columns},minmax(0,1fr))`,gridTemplateRows:`repeat(${columns},minmax(0,1fr))`}">
        <LiveTile v-for="(_,index) in Array(grid)" :key="index" :camera="cameraMap.get(assignments[index]||'')" :state="statuses[assignments[index]||'']" :index="index" :selected="selected===index" :single="grid===1" @select="selected=index" @remove="assignments[index]=''" @drop="assign($event,index)"/>
      </div>
      <div class="grid-toolbar"><span class="toolbar-label">{{t('grid')}}</span><div class="segmented"><button v-for="count in counts" :key="count" :class="{active:grid===count}" @click="grid=count">{{count}}</button></div><span class="spacer"></span><span class="grid-hint" :title="t('streamHint')"><Icon name="info" :size="14"/>{{t('autoStream')}}</span><button class="small subtle" @click="assignments=[]">{{t('clearLayout')}}</button></div>
    </section>
    <DeviceControlPanel v-if="controlOpen" :camera="cameraMap.get(assignments[selected]||'')" @close="controlOpen=false"/>
  </div>
</template>
