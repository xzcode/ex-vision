import Hls from 'hls.js';
import type { StreamInfo } from './types';

export type PlayerState = {state: 'connecting' | 'playing' | 'error'; transport?: string; error?: string; phase?: string; fallbackReason?: string};

/** A single owned live session. Every reconnect closes its previous peer and HLS loader. */
export class LivePlayer {
  private peer?: RTCPeerConnection;
  private hls?: Hls;
  private sessionUrl?: string;
  private controller = new AbortController();
  private token = '';
  private stopped = false;
  private fallbackReason = '';
  constructor(private video: HTMLVideoElement, private notify: (value: PlayerState) => void) {}

  private state(value: PlayerState) {
    const state = {...value, ...(this.fallbackReason ? {fallbackReason: this.fallbackReason} : {})};
    // State-only diagnostics intentionally exclude URLs, SDP and authorization tokens.
    this.video.dispatchEvent(new CustomEvent('vision:player-state', {bubbles:true, detail:state}));
    this.notify(state);
  }

  async start(info: StreamInfo) {
    this.token = info.token;
    this.state({state: 'connecting', phase:'starting'});
    try {
      await this.whep(info);
    } catch (error) {
      this.closePeer();
      if (this.stopped) return;
      this.fallbackReason = error instanceof Error ? error.message : 'WebRTC unavailable';
      if (!info.hlsUrl) {
        this.state({state:'error', error: this.fallbackReason});
        return;
      }
      this.startHls(info.hlsUrl);
    }
  }

  updateToken(token: string) {this.token = token;}

  private async whep(info: StreamInfo) {
    if (!info.whepUrl || !window.RTCPeerConnection) throw new Error('WebRTC unavailable');
    this.state({state:'connecting',transport:'WebRTC',phase:'ice-gathering'});
    const peer = new RTCPeerConnection({iceServers: []});
    this.peer = peer;
    peer.addTransceiver('video', {direction: 'recvonly'});
    peer.addTransceiver('audio', {direction: 'recvonly'});
    const stream = new MediaStream();
    peer.ontrack = event => {stream.addTrack(event.track); this.video.srcObject = stream; void this.video.play().catch(() => {});};
    const offer = await peer.createOffer();
    await peer.setLocalDescription(offer);
    await new Promise<void>((resolve, reject) => {
      const timeout = window.setTimeout(() => {cleanup(); reject(new Error('ICE gathering timed out'));}, 5000);
      const onAbort = () => {cleanup(); reject(new DOMException('Aborted', 'AbortError'));};
      const cleanup = () => {clearTimeout(timeout); peer.removeEventListener('icegatheringstatechange', changed); this.controller.signal.removeEventListener('abort', onAbort);};
      const changed = () => {if (peer.iceGatheringState === 'complete') done();};
      function done() {cleanup(); resolve();}
      peer.addEventListener('icegatheringstatechange', changed);
      this.controller.signal.addEventListener('abort', onAbort, {once: true});
      changed();
    });
    const url = new URL(info.whepUrl, location.href);
    this.state({state:'connecting',transport:'WebRTC',phase:'sdp-request'});
    url.searchParams.set('token', this.token);
    const request = new AbortController();
    const abortRequest = () => request.abort();
    this.controller.signal.addEventListener('abort', abortRequest, {once:true});
    const requestTimeout = window.setTimeout(abortRequest,10000);
    let response: Response;
    let answer: string;
    try {
      response = await fetch(url, {
        method: 'POST', headers: {'Content-Type': 'application/sdp', Authorization: `Bearer ${this.token}`},
        body: peer.localDescription?.sdp, signal: request.signal,
      });
      answer = await response.text();
    } finally {
      clearTimeout(requestTimeout);
      this.controller.signal.removeEventListener('abort', abortRequest);
    }
    if (!response.ok) throw new Error(`WebRTC ${response.status}`);
    const rawLocation = response.headers.get('Location');
    if (rawLocation) {
      const located = new URL(rawLocation, url);
      // The gateway strips /media/webrtc on its upstream request. Restore the public prefix.
      if (url.pathname.startsWith('/media/webrtc/') && !located.pathname.startsWith('/media/webrtc/')) {
        located.pathname = `/media/webrtc${located.pathname}`;
      }
      // A media response can only create a session under the requested WHEP path.
      // Never issue credential-bearing DELETE requests to a supplied third-party origin.
      if (!located.pathname.startsWith(`${url.pathname}/`)) throw new Error('Unexpected WHEP session location');
      located.host = url.host; located.protocol = url.protocol;
      this.sessionUrl = located.toString();
    }
    await peer.setRemoteDescription({type: 'answer', sdp: answer});
    this.state({state:'connecting',transport:'WebRTC',phase:'peer-connection'});
    await new Promise<void>((resolve, reject) => {
      const timeout = window.setTimeout(() => {cleanup(); reject(new Error('WebRTC connection timed out'));}, 10000);
      const cleanup = () => {clearTimeout(timeout); peer.removeEventListener('connectionstatechange', changed); this.controller.signal.removeEventListener('abort', aborted);};
      const aborted = () => {cleanup(); reject(new DOMException('Aborted','AbortError'));};
      const changed = () => {
        if (peer.connectionState === 'connected') {cleanup(); resolve();}
        else if (peer.connectionState === 'failed' || peer.connectionState === 'closed') {cleanup(); reject(new Error('WebRTC connection failed'));}
      };
      peer.addEventListener('connectionstatechange', changed);
      this.controller.signal.addEventListener('abort', aborted, {once:true}); changed();
    });
    if (this.stopped) return;
    this.state({state:'connecting',transport:'WebRTC',phase:'awaiting-decoded-frame'});
    await this.firstFrame();
    this.state({state:'playing', transport:'WebRTC',phase:'ready'});
    peer.onconnectionstatechange = () => {
      if (!this.stopped && (peer.connectionState === 'failed' || peer.connectionState === 'disconnected')) {
        this.fallbackReason = `WebRTC ${peer.connectionState}`;
        this.closePeer(); this.startHls(info.hlsUrl);
      }
    };
  }

  private async firstFrame() {
    await new Promise<void>((resolve,reject) => {
      const started = performance.now();
      const check = () => {
        if (this.stopped) {clearInterval(interval);reject(new DOMException('Aborted','AbortError'));}
        else if (this.video.videoWidth > 0 && this.video.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA) {clearInterval(interval);resolve();}
        else if (performance.now()-started > 8000) {clearInterval(interval);reject(new Error('No decoded video frames received'));}
      };
      const interval = window.setInterval(check,100);check();
    });
  }

  private startHls(source: string) {
    if (this.stopped) return;
    this.video.srcObject = null;
    this.state({state:'connecting',transport:'HLS',phase:'loading-manifest'});
    if (Hls.isSupported()) {
      let recoveries = 0;
      const hls = new Hls({
        lowLatencyMode: true, maxBufferLength: 12, backBufferLength: 5,
        xhrSetup: (xhr, rawUrl) => {
          const url = new URL(rawUrl, location.href); url.searchParams.set('token', this.token);
          xhr.open('GET', url); xhr.setRequestHeader('Authorization', `Bearer ${this.token}`);
        },
      });
      this.hls?.destroy(); this.hls = hls;
      hls.attachMedia(this.video);
      hls.loadSource(source);
      hls.on(Hls.Events.MANIFEST_PARSED, () => {void this.video.play().catch(() => {});});
      let waitingForFrame = false;
      hls.on(Hls.Events.FRAG_BUFFERED, () => {
        if (waitingForFrame) return; waitingForFrame = true;
        this.state({state:'connecting',transport:'HLS',phase:'awaiting-decoded-frame'});
        void this.firstFrame().then(() => {if (!this.stopped) this.state({state:'playing',transport:'HLS',phase:'ready'});}).catch(error => {if (!this.stopped) this.state({state:'error',transport:'HLS',error: String(error)});});
      });
      hls.on(Hls.Events.ERROR, (_event, data) => {
        if (!data.fatal || this.stopped) return;
        if (++recoveries <= 2 && data.type === Hls.ErrorTypes.MEDIA_ERROR) hls.recoverMediaError();
        else {hls.destroy(); this.state({state:'error',transport:'HLS',error:data.details});}
      });
    } else if (this.video.canPlayType('application/vnd.apple.mpegurl')) {
      // Safari native HLS relies on MediaMTX's session cookie after the initial authorized request.
      const url = new URL(source, location.href); url.searchParams.set('token', this.token);
      this.video.src = url.toString();
      this.video.onplaying = () => this.state({state:'playing',transport:'HLS',phase:'ready'});
      this.video.onerror = () => this.state({state:'error',transport:'HLS',error:'Native HLS playback failed'});
      void this.video.play().catch(() => {});
    } else this.state({state:'error',transport:'HLS',error:'Unsupported browser or codec'});
  }

  private closePeer() {
    if (this.peer) {this.peer.onconnectionstatechange = null; this.peer.ontrack = null; this.peer.close(); this.peer = undefined;}
    if (this.sessionUrl) {
      const session = this.sessionUrl; this.sessionUrl = undefined;
      void fetch(session, {method:'DELETE', headers:{Authorization:`Bearer ${this.token}`}, keepalive:true}).catch(() => {});
    }
  }

  stop() {
    this.stopped = true; this.controller.abort(); this.closePeer(); this.hls?.destroy(); this.hls = undefined;
    const stream = this.video.srcObject as MediaStream | null; stream?.getTracks().forEach(track => track.stop());
    this.video.srcObject = null; this.video.pause(); this.video.removeAttribute('src'); this.video.load();
    this.video.onplaying = null; this.video.onerror = null;
  }
}
