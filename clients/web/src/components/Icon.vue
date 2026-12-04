<script setup lang="ts">
withDefaults(defineProps<{name: string; size?: number}>(), {size: 18});
const paths: Record<string, string> = {
 menu:'M4 6h16 M4 12h16 M4 18h16',ai:'M8 4h8v4h4v8h-4v4H8v-4H4V8h4z M9 9h6v6H9z',archive:'M3 4h18v5H3z M5 9v12h14V9 M9 13h6',
 mic:'M9 3h6v10a3 3 0 0 1-6 0z M5 11v2a7 7 0 0 0 14 0v-2 M12 20v3 M8 23h8', alarms:'M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9 M10 21h4', control:'M12 2v4 M12 18v4 M2 12h4 M18 12h4 M12 6a6 6 0 1 0 0 12 6 6 0 0 0 0-12 M12 10v4 M10 12h4', camera:'M3 7h12v10H3z M15 10l6-3v10l-6-3', live:'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
 playback:'M5 3h14v18H5z M9 8l6 4-6 4z', devices:'M4 4h16v12H4z M8 20h8 M12 16v4', exports:'M12 3v12 M7 10l5 5 5-5 M4 16v5h16v-5',
 settings:'M9 3h6l1 3 3 1 2 5-2 5-3 1-1 3H9l-1-3-3-1-2-5 2-5 3-1z M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
 search:'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0 M15 15l6 6', plus:'M12 5v14 M5 12h14', close:'M6 6l12 12 M18 6 6 18',
 chevron:'M9 5l7 7-7 7', down:'M5 9l7 7 7-7', refresh:'M20 7v5h-5 M4 17v-5h5 M5.5 7a7 7 0 0 1 12-2l2.5 7 M4 12l2.5 7a7 7 0 0 0 12-2',
 recordLocal:'M20 12a8 8 0 1 1-16 0 8 8 0 0 1 16 0z M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0z', stopLocal:'M6 6h12v12H6z', play:'M7 4l14 8-14 8z', pause:'M7 4v16 M17 4v16', fullscreen:'M8 3H3v5 M16 3h5v5 M3 16v5h5 M21 16v5h-5',
 mute:'M11 4 6 8H3v8h3l5 4z M16 9l6 6 M22 9l-6 6', volume:'M11 4 6 8H3v8h3l5 4z M16 8a6 6 0 0 1 0 8 M19 4a11 11 0 0 1 0 16',
 snapshot:'M8 4h8l2 3h4v14H2V7h4z M16 13a4 4 0 1 1-8 0 4 4 0 0 1 8 0', zoom:'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0 M15 15l6 6 M7 10h6 M10 7v6',
 window:'M3 3h18v18H3z M3 8h18', trash:'M4 6h16 M9 6V3h6v3 M6 6l1 15h10l1-15 M10 10v7 M14 10v7',
 edit:'M4 16 16 4l4 4L8 20H4z M13 7l4 4', storage:'M3 4h18v6H3z M3 14h18v6H3z M6 7h1 M6 17h1',
 lock:'M5 10h14v11H5z M8 10V6a4 4 0 0 1 8 0v4 M12 14v3', logout:'M10 3H3v18h7 M9 12h12 M16 7l5 5-5 5',
 check:'M4 12l5 5L20 6', warning:'M12 3 2 21h20z M12 9v5 M12 17h.01', network:'M12 3v6 M4 15v-5h16v5 M1 15h6v6H1z M9 15h6v6H9z M17 15h6v6h-6z',
 calendar:'M3 5h18v16H3z M7 2v6 M17 2v6 M3 10h18', copy:'M8 8h13v13H8z M16 8V3H3v13h5', eye:'M2 12s4-7 10-7 10 7 10 7-4 7-10 7-10-7-10-7 M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
 upload:'M12 16V3 M7 8l5-5 5 5 M4 16v5h16v-5', clock:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0 M12 6v6l4 2', info:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0 M12 11v6 M12 7h.01',
};
</script>
<template><svg :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path :d="paths[name] || paths.camera" /></svg></template>
