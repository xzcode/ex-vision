/* Real WHEP smoke: succeeds only after Chromium has decoded incoming video frames. */
const fs = require('node:fs');
const { pathToFileURL } = require('node:url');
const { chromium } = require('playwright');

(async () => {
  const config = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  // Optional local fallback for execution hosts without an installed Chromium.
  // CI uses official Chrome because media acceptance requires its H264 codecs.
  const fallback = process.env.VISION_CHROMIUM_MODULE
    ? (await import(pathToFileURL(process.env.VISION_CHROMIUM_MODULE).href)).default : undefined;
  const browser = await chromium.launch({
    headless: true,
    ...(fallback ? { executablePath: await fallback.executablePath() } : process.env.VISION_CHROMIUM
      ? { executablePath: process.env.VISION_CHROMIUM } : process.env.VISION_CHROMIUM_CHANNEL
        ? { channel: process.env.VISION_CHROMIUM_CHANNEL } : {}),
    args: [...(fallback ? fallback.args : ['--no-sandbox']), '--allow-loopback-in-peer-connection'],
  });
  try {
    const page = await browser.newPage();
    await page.goto(`${config.app}/api/auth/status`);
    const result = await page.evaluate(async ({ url, token }) => {
      const video = document.createElement('video');
      video.muted = true;
      video.autoplay = true;
      document.body.append(video);
      const h264Codecs = (RTCRtpReceiver.getCapabilities('video')?.codecs || [])
        .filter(codec => codec.mimeType.toLowerCase() === 'video/h264');
      const mp4Support = video.canPlayType('video/mp4; codecs="avc1.42E01E"');
      if (!h264Codecs.length) throw new Error('This browser build does not provide a WebRTC H264 decoder');
      const pc = new RTCPeerConnection({ iceServers: [] });
      pc.addTransceiver('video', { direction: 'recvonly' });
      pc.addTransceiver('audio', { direction: 'recvonly' });
      const stream = new MediaStream();
      pc.ontrack = ({ track }) => {
        stream.addTrack(track);
        video.srcObject = stream;
        video.play().catch(() => {});
      };
      let session;
      let offerData;
      let candidateFailure;
      let sendQueue = Promise.resolve();
      let candidatesSent = 0;
      let diagnostic = {};
      const pendingCandidates = [];
      function sendCandidate(candidate) {
        const section = offerData.sections[candidate.sdpMLineIndex];
        const fragment = `a=ice-ufrag:${offerData.ufrag}\r\na=ice-pwd:${offerData.pwd}\r\n`
          + `m=${section.split('\r\n')[0]}\r\na=mid:${candidate.sdpMid}\r\na=${candidate.candidate}\r\n`;
        sendQueue = sendQueue.then(async () => {
          const response = await fetch(session, {
            method: 'PATCH',
            headers: { 'Content-Type': 'application/trickle-ice-sdpfrag', 'If-Match': '*', Authorization: `Bearer ${token}` },
            body: fragment,
          });
          if (response.status !== 204) throw new Error(`ICE PATCH returned ${response.status}`);
          candidatesSent++;
        }).catch((error) => { candidateFailure = error; });
      }
      pc.onicecandidate = ({ candidate }) => {
        if (!candidate) return;
        if (session) sendCandidate(candidate);
        else pendingCandidates.push(candidate);
      };
      try {
        await pc.setLocalDescription(await pc.createOffer());
        const sdp = pc.localDescription.sdp;
        offerData = {
          ufrag: sdp.match(/^a=ice-ufrag:(.+)$/m)[1].trim(),
          pwd: sdp.match(/^a=ice-pwd:(.+)$/m)[1].trim(),
          sections: sdp.split('m=').slice(1),
        };
        const response = await fetch(url, {
          method: 'POST',
          headers: { 'Content-Type': 'application/sdp', Authorization: `Bearer ${token}` },
          body: pc.localDescription.sdp,
        });
        if (response.status !== 201) throw new Error(`WHEP returned ${response.status}: ${(await response.text()).slice(0, 500)}`);
        const location = response.headers.get('Location');
        if (!location) throw new Error('WHEP omitted session Location');
        session = new URL(location, url).href;
        await pc.setRemoteDescription({ type: 'answer', sdp: await response.text() });
        pendingCandidates.splice(0).forEach(sendCandidate);
        const deadline = Date.now() + 20000;
        while (Date.now() < deadline) {
          if (candidateFailure) throw candidateFailure;
          const stats = await pc.getStats();
          const videoStats = [...stats.values()].find((s) => s.type === 'inbound-rtp' && s.kind === 'video');
          const selectedPair = [...stats.values()].find((s) => s.type === 'candidate-pair' && s.state === 'succeeded');
          diagnostic = { connection: pc.connectionState, ice: pc.iceConnectionState, gathering: pc.iceGatheringState,
            candidatesSent, selectedPair: Boolean(selectedPair), bytesReceived: videoStats?.bytesReceived || 0,
            framesReceived: videoStats?.framesReceived || 0, framesDecoded: videoStats?.framesDecoded || 0,
            readyState: video.readyState, videoError: video.error?.code || null, mp4Support, h264Codecs: h264Codecs.length };
          if (videoStats && videoStats.framesDecoded >= 3 && video.videoWidth > 0) {
            return { framesDecoded: videoStats.framesDecoded, width: video.videoWidth, height: video.videoHeight,
              state: pc.connectionState, mp4Support };
          }
          if (pc.connectionState === 'failed') throw new Error('WebRTC connection failed: ' + JSON.stringify(diagnostic));
          await new Promise((resolve) => setTimeout(resolve, 250));
        }
        throw new Error('WebRTC decoded-frame deadline exceeded: ' + JSON.stringify(diagnostic));
      } finally {
        pc.close();
        if (session) await fetch(session, { method: 'DELETE', headers: { Authorization: `Bearer ${token}` } }).catch(() => {});
      }
    }, config);
    console.log(JSON.stringify({ ...result, browser: await browser.version() }));
  } finally {
    await browser.close();
  }
})().catch((error) => {
  // SDP and the ticket intentionally never appear in output.
  console.error(error.message);
  process.exitCode = 1;
});
