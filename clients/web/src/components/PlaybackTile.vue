<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue';
import type { Camera, RecordingSegment } from '../types';import { t } from '../i18n';import Icon from './Icon.vue';
const props=defineProps<{camera:Camera;segments:RecordingSegment[];timestamp:number;playing:boolean;speed:number}>();
const video=ref<HTMLVideoElement>();const error=ref(false);let generation=0;
const segment=computed(()=>props.segments.find(item=>Date.parse(item.start)<=props.timestamp && Date.parse(item.end)>props.timestamp));
function apply(){if(!video.value||!segment.value)return;const target=Math.max(0,(props.timestamp-Date.parse(segment.value.start))/1000);if(video.value.readyState>0&&Math.abs(video.value.currentTime-target)>.85)video.value.currentTime=target;video.value.playbackRate=props.speed;if(props.playing)void video.value.play().catch(()=>{});else video.value.pause();}
watch(()=>segment.value?.id,async()=>{const current=++generation;error.value=false;await nextTick();if(current!==generation||!video.value)return;video.value.pause();if(segment.value){video.value.src=segment.value.playbackUrl||`/api/recordings/${segment.value.id}/file`;video.value.load();}else {video.value.removeAttribute('src');video.value.load();}},{immediate:true});
watch(()=>[props.timestamp,props.playing,props.speed],apply);
onBeforeUnmount(()=>{generation++;video.value?.pause();});
</script>
<template><section class="playback-tile"><div class="tile-top"><Icon name="camera" :size="14"/><strong>{{camera.name}}</strong><span class="spacer"></span><span class="tile-quality">{{segment?new Date(timestamp).toLocaleTimeString():''}}</span></div><video ref="video" playsinline muted @loadedmetadata="apply" @error="error=true"/><div v-if="!segment||error" class="tile-state"><Icon name="playback" :size="32"/><span>{{error?t('videoError'):t('noCoverage')}}</span></div></section></template>
