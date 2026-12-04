/* End-to-end workbench acceptance against a real server and real synthetic RTSP source.
 * JSON stdin: {appUrl, username, password, cameraId, start, end, outputDir?, ffprobe?}.
 * No API responses, videos, peer connections, clocks or media frames are mocked.
 * The calling fixture owns the backend, MediaMTX and publisher lifecycle.
 */
const fs = require('node:fs');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { spawnSync } = require('node:child_process');
const assert = require('node:assert/strict');

const root = path.resolve(__dirname, '../../..');
let playwright;
try { playwright = require('playwright'); }
catch {
  if (!process.env.CODEX_PRIMARY_RUNTIME_NODE_MODULES) throw new Error('Install Playwright or configure NODE_PATH before running workbench acceptance');
  playwright = require(path.join(process.env.CODEX_PRIMARY_RUNTIME_NODE_MODULES, 'playwright'));
}

(async () => {
  const config = JSON.parse(fs.readFileSync(0, 'utf8'));
  for (const key of ['appUrl', 'username', 'password', 'cameraId', ...(config.clientOnly ? [] : ['start','end'])]) assert.ok(config[key], `Missing ${key}`);
  const app = new URL(config.appUrl);
  assert.ok(['http:', 'https:'].includes(app.protocol), 'appUrl must be HTTP(S)');
  const output = path.resolve(config.outputDir || path.join(root, '.artifacts/media-smoke'));
  fs.mkdirSync(output, { recursive: true });
  const sanitize = value => String(value).split(config.password).join('[REDACTED]')
    .replace(/([?&](?:token|jwt|ticket|password|secret)=)[^&\s"']+/gi, '$1[REDACTED]')
    .replace(/Bearer\s+[A-Za-z0-9._-]+/g, 'Bearer [REDACTED]');
  const modulePath = process.env.VISION_CHROMIUM_MODULE || path.join(root, '.tools/ui-browser/node_modules/@sparticuz/chromium/build/index.js');
  const useFallback = !config.chromiumExecutable && !process.env.VISION_CHROMIUM && !process.env.VISION_CHROMIUM_CHANNEL
    && !fs.existsSync(playwright.chromium.executablePath()) && fs.existsSync(modulePath);
  const fallback = process.env.VISION_CHROMIUM_MODULE || useFallback
    ? (await import(pathToFileURL(modulePath).href)).default : undefined;
  const browser = await playwright.chromium.launch({
    headless: true,
    ...(fallback ? { executablePath: await fallback.executablePath() }
      : config.chromiumExecutable || process.env.VISION_CHROMIUM ? { executablePath: config.chromiumExecutable || process.env.VISION_CHROMIUM }
        : process.env.VISION_CHROMIUM_CHANNEL ? {channel:process.env.VISION_CHROMIUM_CHANNEL} : {}),
    args: [...(fallback ? fallback.args : ['--no-sandbox']), '--allow-loopback-in-peer-connection', '--autoplay-policy=no-user-gesture-required', '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'],
  });
  const report = { success: false, mocked: false, checks: [], pageErrors: [] };
  const network = {cameraPolls:0,streamInfoRequests:0,whepPosts:0,hlsManifests:0,whepResponses:[],failures:[]};
  const started = Date.now();
  let page;
  async function diagnostics() {
    if (!page) return;
    const state = await page.evaluate(() => {
      const video = document.querySelector('.live-tile video');
      const tile = document.querySelector('.live-tile');
      return {
        transport: tile?.dataset.playerTransport,
        phase: tile?.dataset.playerPhase,
        state: tile?.dataset.playerState,
        fallbackReason: tile?.dataset.playerFallback,
        video: video ? {readyState:video.readyState,networkState:video.networkState,width:video.videoWidth,height:video.videoHeight,
          paused:video.paused,currentTime:video.currentTime,errorCode:video.error?.code,error:video.error?.message,
          decodedFrames:video.getVideoPlaybackQuality?.().totalVideoFrames,hasMediaStream:!!video.srcObject} : null,
        events: window.__visionPlayerEvents || [],
      };
    }).catch(() => null);
    report.liveDiagnostics = state;
    report.network = network;
  }
  try {
    const context = await browser.newContext({viewport: {width: 1440, height: 900}, locale: 'en-US', timezoneId: 'UTC', acceptDownloads: true});
    if (!config.clientOnly) await context.grantPermissions(['microphone'],{origin:app.origin});
    await context.addInitScript(() => {
      if (!navigator.mediaDevices?.getUserMedia) return;
      const capture=navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
      navigator.mediaDevices.getUserMedia=async constraints=>{const stream=await capture(constraints);window.__visionTestMicrophone=stream;return stream;};
      localStorage.setItem('vision.language', 'en');
      localStorage.setItem('vision.theme', 'grey');
      localStorage.setItem('vision.grid', '1');
      localStorage.setItem('vision.layout', '[]');
      window.__visionPlayerEvents = [];
      document.addEventListener('vision:player-state', event => {
        window.__visionPlayerEvents.push({at:Math.round(performance.now()),...event.detail});
        if (window.__visionPlayerEvents.length > 60) window.__visionPlayerEvents.shift();
      });
    });
    page = await context.newPage();
    page.setDefaultTimeout(20000);
    page.on('pageerror', error => report.pageErrors.push(sanitize(error.message)));
    page.on('request', request => {
      const url = new URL(request.url());
      if (request.method() === 'GET' && url.pathname === `/api/cameras/${config.cameraId}/stream`) network.streamInfoRequests++;
      if (request.method() === 'POST' && url.pathname.endsWith('/whep')) network.whepPosts++;
      if (url.pathname.endsWith('.m3u8')) network.hlsManifests++;
      if (config.clientOnly && ['POST','PUT','PATCH'].includes(request.method()) && /\/api\/(recordings|exports)(\/|$)/.test(url.pathname))
        network.recordingWrites=(network.recordingWrites||0)+1;
    });
    page.on('response', response => {
      const url = new URL(response.url());
      if (url.pathname === '/api/cameras' && response.request().method() === 'GET' && response.ok()) network.cameraPolls++;
      if (url.pathname.endsWith('/whep') && response.request().method() === 'POST') network.whepResponses.push({at:Date.now()-started,status:response.status()});
    });
    page.on('requestfailed', request => {
      if (network.failures.length >= 30) return;
      const url = new URL(request.url());
      network.failures.push({at:Date.now()-started,method:request.method(),path:url.pathname,error:sanitize(request.failure()?.errorText || 'Failed')});
    });
    await page.goto(new URL('/#live', app).href);
    report.capabilities = await page.evaluate(() => {
      const video = document.createElement('video');
      return {userAgent:navigator.userAgent,h264Mp4:video.canPlayType('video/mp4; codecs="avc1.42E01E"'),
        h264MediaSource:!!window.MediaSource && MediaSource.isTypeSupported('video/mp4; codecs="avc1.42E01E"'),
        webRtcVideoCodecs:window.RTCRtpReceiver?.getCapabilities('video')?.codecs.map(codec => ({mimeType:codec.mimeType,sdpFmtpLine:codec.sdpFmtpLine})) || []};
    });
    await page.getByRole('button', {name: 'Sign in', exact: true}).waitFor();
    await page.getByLabel('Username', {exact: true}).fill(config.username);
    await page.getByLabel('Password', {exact: true}).fill(config.password);
    await page.getByRole('button', {name: 'Sign in', exact: true}).click();
    await page.locator('.app-shell').waitFor();
    const response = await page.request.get(new URL('/api/cameras', app).href);
    assert.equal(response.status(), 200, 'UI login must establish a valid session cookie');
    const camera = (await response.json()).find(item => item.id === config.cameraId);
    assert.ok(camera, 'The fixture camera must exist in the authenticated camera list');
    report.checks.push('Workbench login establishes a real authenticated session');

    await page.locator('.camera-row').filter({hasText: camera.name}).first().click();
    await page.waitForFunction(() => {
      const video = document.querySelector('.live-tile video');
      return video && video.readyState >= 2 && video.videoWidth > 0 && !video.paused
        && (video.getVideoPlaybackQuality?.().totalVideoFrames || 0) >= 3;
    }, null, {timeout: 65000});
    const live = await page.locator('.live-tile video').evaluate(video => ({
      width: video.videoWidth, height: video.videoHeight, currentTime: video.currentTime,
      decodedFrames: video.getVideoPlaybackQuality().totalVideoFrames,
    }));
    await page.waitForFunction(before => {
      const video = document.querySelector('.live-tile video');
      return video && video.getVideoPlaybackQuality().totalVideoFrames > before + 2;
    }, live.decodedFrames, {timeout: 15000});
    report.live = {...live, transport: (await page.locator('.live-tile .transport').innerText()).trim()};
    assert.ok(['WebRTC', 'HLS'].includes(report.live.transport), 'A real supported playback transport must be selected');
    const stableVideo = await page.locator('.live-tile video').elementHandle();
    const stability = {cameraPolls:network.cameraPolls,streamInfoRequests:network.streamInfoRequests,whepPosts:network.whepPosts,started:Date.now()};
    // The management shell refreshes cameras every seven seconds. This hold is a
    // regression check for accidental reconnection when identical camera objects
    // are replaced by status polling, not an artificial media-frame delay.
    await page.waitForTimeout(16500);
    assert.ok(network.cameraPolls - stability.cameraPolls >= 2, 'Observe at least two real camera refresh polls during continuous playback');
    assert.equal(network.streamInfoRequests, stability.streamInfoRequests, 'Unchanged camera polling must not create another viewer session');
    assert.equal(network.whepPosts, stability.whepPosts, 'Unchanged camera polling must not renegotiate WHEP');
    const afterPolls = await stableVideo.evaluate(video => ({same:video.isConnected && video===document.querySelector('.live-tile video'),
      readyState:video.readyState,paused:video.paused,currentTime:video.currentTime,decodedFrames:video.getVideoPlaybackQuality().totalVideoFrames}));
    assert.ok(afterPolls.same && afterPolls.readyState >= 2 && !afterPolls.paused && afterPolls.decodedFrames > live.decodedFrames + 3,
      'The same live video must continue decoding across management refreshes');
    report.live.stability = {observedMs:Date.now()-stability.started,cameraPolls:network.cameraPolls-stability.cameraPolls,...afterPolls};
    await diagnostics();
    await page.screenshot({path: path.join(output, 'live-workbench.png')});
    report.checks.push('LivePlayer displays and advances decoded video frames in the workbench');
    report.checks.push('Live playback retains its session and keeps decoding across two camera refresh polls');

    if (config.clientOnly) {
      const summary = await page.request.get(new URL('/api/system', app).href);
      assert.equal(summary.status(),200);
      assert.equal((await summary.json()).serverRecordingEnabled,false);
      await page.getByRole('button',{name:'Start local recording',exact:true}).click();
      await page.locator('.live-tile[data-local-recording-state="recording"]').waitFor();
      const baseline=await page.locator('.live-tile video').evaluate(v=>v.getVideoPlaybackQuality().totalVideoFrames);
      await page.waitForFunction(before=>{
        const tile=document.querySelector('.live-tile'), v=tile?.querySelector('video');
        return Number(tile?.dataset.localBytes)>1024 && v?.getVideoPlaybackQuality().totalVideoFrames>before+25;
      },baseline,{timeout:20000});
      await page.getByRole('button',{name:'Stop local recording',exact:true}).click();
      const panel=page.getByRole('dialog',{name:'Local recordings',exact:true});
      await panel.locator('[data-local-clip-state="ready"]').waitFor({timeout:20000});
      const pending=page.waitForEvent('download');
      await panel.getByRole('button',{name:'Download local clip',exact:true}).click();
      const download=await pending;
      const extension=path.extname(download.suggestedFilename());
      assert.ok(['.mp4','.webm'].includes(extension),'Local recorder must name its real encoder format');
      const file=path.join(output,'client-local-recording'+extension);
      await download.saveAs(file);
      assert.equal(await download.failure(),null,'Client download must actually finish');
      const size=fs.statSync(file).size;
      assert.ok(size>1024,'A local video file was written');
      const probe=spawnSync(config.ffprobe||'ffprobe',['-v','error','-select_streams','v:0','-count_frames','-show_entries','stream=codec_name,width,height,nb_read_frames','-of','json',file],{encoding:'utf8',timeout:30000});
      assert.equal(probe.status,0,'ffprobe must read and decode the actual client file: '+probe.stderr);
      const stream=JSON.parse(probe.stdout).streams?.[0];
      assert.ok(stream?.width>0&&stream.height>0&&Number(stream.nb_read_frames)>=3,'Local clip must contain decoded video frames');
      report.localRecording={bytes:size,codec:stream.codec_name,width:stream.width,height:stream.height,decodedFrames:Number(stream.nb_read_frames),transport:report.live.transport};
      assert.equal(network.recordingWrites||0,0,'Client recording must not write recordings or export jobs to the server');
      // Stopping recording may not interrupt the underlying live player.
      await page.waitForFunction(before=>{
        const v=document.querySelector('.live-tile video');
        return v?.getVideoPlaybackQuality().totalVideoFrames>before+30&&!v.paused;
      },baseline,{timeout:10000});
      assert.equal(network.streamInfoRequests,stability.streamInfoRequests,'Local recording must not create a second viewer session');
      await page.screenshot({path:path.join(output,'client-local-recordings.png')});
      report.checks.push('Actual local video download passes ffprobe decoded-frame validation without server recording writes');
      report.checks.push('Live player keeps decoding after local recording stops');

      // A new page in the same profile must read the disk-backed library, not an
      // in-memory Blob from the previous JavaScript context.
      const original=fs.readFileSync(file);
      await panel.getByRole('button',{name:'Close',exact:true}).last().click();
      await page.reload();
      await page.locator('.app-shell').waitFor();
      await page.getByRole('button',{name:'Local recordings',exact:true}).click();
      await panel.locator('[data-local-clip-state="ready"]').waitFor({timeout:20000});
      await panel.getByLabel('Search local recordings',{exact:true}).fill('nonexistent-recording-for-test');
      await panel.getByText('No matching local recordings',{exact:true}).waitFor();
      await panel.getByLabel('Search local recordings',{exact:true}).fill(camera.name);
      const ready=panel.locator('[data-local-clip-state="ready"]');
      assert.equal(await ready.count(),1,'Finalized clip must survive reloading the workbench');
      await ready.getByRole('button',{name:'Play local clip',exact:true}).click();
      await page.waitForFunction(()=>{
        const v=document.querySelector('.local-clip-preview video');
        return v&&v.readyState>=2&&v.videoWidth>0&&(v.getVideoPlaybackQuality?.().totalVideoFrames||0)>=3;
      },null,{timeout:20000});
      const preview=await panel.locator('.local-clip-preview video').evaluate(v=>({
        width:v.videoWidth,height:v.videoHeight,decodedFrames:v.getVideoPlaybackQuality().totalVideoFrames,
        localSource:v.currentSrc.startsWith('blob:')
      }));
      assert.ok(preview.localSource,'Local clip playback must use a client Blob, never a server media endpoint');
      report.localRecording.restoredPreview=preview;
      await page.screenshot({path:path.join(output,'client-local-restored-preview.png')});
      const again=page.waitForEvent('download');
      await ready.getByRole('button',{name:'Download local clip',exact:true}).click();
      const restored=await again;
      const restoredPath=path.join(output,'client-local-restored'+extension);
      await restored.saveAs(restoredPath);
      assert.equal(await restored.failure(),null);
      assert.ok(fs.readFileSync(restoredPath).equals(original),'Restored recording must be byte-identical to first download');
      report.localRecording.restoredByteIdentical=true;
      page.once('dialog',dialog=>dialog.accept());
      await ready.getByRole('button',{name:'Delete local clip',exact:true}).click();
      await panel.getByText('No matching local recordings',{exact:true}).waitFor();
      await panel.getByRole('button',{name:'Close',exact:true}).last().click();
      await page.reload();
      await page.locator('.app-shell').waitFor();
      await page.getByRole('button',{name:'Local recordings',exact:true}).click();
      await panel.getByText('Start a recording using the record button on a playing camera tile.',{exact:true}).waitFor();
      assert.equal(await panel.locator('[data-local-clip-state]').count(),0,'Deleting a local clip must persist across reload');
      assert.equal(network.recordingWrites||0,0);
      assert.deepEqual(report.pageErrors,[]);
      report.checks.push('Finalized local recording survives page reload, filters by camera and decodes frames through a client Blob');
      report.checks.push('Reloaded recording downloads byte-identically; deletion persists across reload');
      report.localRecording.deletedAcrossReload=true;
      report.success=true;report.browser=await browser.version();
      fs.writeFileSync(path.join(output,'ui-media-result.json'),JSON.stringify(report,null,2));
      process.stdout.write(JSON.stringify(report)+'\n');
      return;
    }

    // Chromium supplies synthetic microphone samples; the real RTSP fixture has no backchannel.
    // This checks actual permission/capture teardown after the server rejects negotiation.
    await page.getByRole('button',{name:'Device control',exact:true}).click();
    await page.getByRole('button',{name:'Start microphone',exact:true}).click();
    await page.locator('.talk-panel .alert.error').waitFor({timeout:25000});
    await page.waitForFunction(()=>window.__visionTestMicrophone?.getTracks().length>0&&window.__visionTestMicrophone.getTracks().every(track=>track.readyState==='ended'));
    await page.getByRole('button',{name:'Start microphone',exact:true}).waitFor();
    report.checks.push('Synthetic browser microphone is released after actual RTSP backchannel rejection');
    report.microphoneInput='Chromium synthetic audio device; no human microphone';
    await page.locator('.workspace-toolbar').getByRole('button',{name:'Device control',exact:true}).click();

    await page.getByRole('button', {name: 'Playback', exact: true}).click();
    const cameraRows = page.locator('.playback-camera');
    await cameraRows.first().waitFor();
    for (const row of await cameraRows.all()) {
      const target = (await row.innerText()).includes(camera.name);
      await row.getByRole('checkbox').setChecked(target);
    }
    const date = new Date(config.start).toISOString().slice(0, 10);
    await page.getByLabel('Date', {exact: true}).fill(date);
    await page.locator('.timeline-segment').last().waitFor({timeout: 20000});
    // Finalized short segments have a minimum visible width. Selecting their bar
    // invokes the application's segment-selection handler, not internal app state.
    await page.locator('.timeline-segment').last().click();
    await page.getByRole('button', {name: 'Play', exact: true}).click();
    await page.waitForFunction(() => {
      const video = document.querySelector('.playback-tile video');
      return video && video.readyState >= 2 && video.videoWidth > 0 && !video.paused
        && video.currentTime >= 0.15 && (video.getVideoPlaybackQuality?.().totalVideoFrames || 0) >= 3;
    }, null, {timeout: 20000});
    report.playback = await page.locator('.playback-tile video').evaluate(video => ({
      width: video.videoWidth, height: video.videoHeight, currentTime: video.currentTime,
      decodedFrames: video.getVideoPlaybackQuality().totalVideoFrames,
      sourcePath: new URL(video.currentSrc).pathname,
    }));
    assert.match(report.playback.sourcePath, /^\/api\/recordings\/[^/]+\/file$/, 'Playback must use an authenticated real recording endpoint');
    await page.getByRole('button', {name: 'Pause', exact: true}).click();
    await page.screenshot({path: path.join(output, 'playback-workbench.png')});
    report.checks.push('PlaybackTile decodes an actual finalized recording selected from the timeline');

    await page.getByRole('button', {name: 'Export clip', exact: true}).click();
    const dialog = page.getByRole('dialog');
    await dialog.locator('select').selectOption(config.cameraId);
    // Whole-second values stay strictly inside the finalized range supplied by the fixture.
    const start = new Date(Math.ceil(Date.parse(config.start) / 1000) * 1000);
    const end = new Date(Math.floor(Date.parse(config.end) / 1000) * 1000);
    assert.ok(end.getTime() - start.getTime() >= 1000, 'Fixture needs at least one full second of export coverage');
    await dialog.getByLabel('Start', {exact: true}).fill(start.toISOString().slice(0, 19));
    await dialog.getByLabel('End', {exact: true}).fill(end.toISOString().slice(0, 19));
    const createdResponse = page.waitForResponse(result => new URL(result.url()).pathname === '/api/exports' && result.request().method() === 'POST');
    await dialog.getByRole('button', {name: 'Create export', exact: true}).click();
    const created = await createdResponse;
    assert.ok(created.ok(), `UI export request failed with HTTP ${created.status()}: ${sanitize(await created.text())}`);
    const job = await created.json();
    await dialog.getByText('Export queued. Progress is available in Exports.', {exact: true}).waitFor();
    await dialog.getByRole('button', {name: 'Close', exact: true}).last().click();
    await page.getByRole('button', {name: 'Exports', exact: true}).click();
    const downloadLink = page.locator(`a[href$="/api/exports/${job.id}/file"]`);
    await downloadLink.waitFor({timeout: 65000});
    const pendingDownload = page.waitForEvent('download');
    await downloadLink.click();
    const download = await pendingDownload;
    const file = path.join(output, 'ui-export.mp4');
    await download.saveAs(file);
    assert.equal(await download.failure(), null, 'Actual export download must finish');
    const clip = fs.readFileSync(file);
    assert.ok(clip.length > 1024 && clip.subarray(0, 64).includes(Buffer.from('ftyp')), 'UI download must contain a non-empty MP4 file');
    const probe = spawnSync(config.ffprobe || 'ffprobe', ['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_name,width,height:format=duration', '-of', 'json', file], {encoding: 'utf8', timeout: 20000});
    assert.equal(probe.status, 0, 'ffprobe must accept the MP4 downloaded through the UI');
    const media = JSON.parse(probe.stdout);
    assert.ok(media.streams?.[0]?.width > 0 && Number(media.format?.duration) > 0, 'Export must contain a real video stream and duration');
    report.export = {bytes: clip.length, codec: media.streams[0].codec_name, duration: Number(media.format.duration)};
    await page.screenshot({path: path.join(output, 'exports-workbench.png')});
    report.checks.push('UI range export completes, downloads through the session and passes ffprobe');
    await page.setViewportSize({width:390,height:844});
    async function phoneRoute(name){
      await page.getByRole('button',{name:'Navigation',exact:true}).click();
      await page.locator('.app-header nav').getByRole('button',{name,exact:true}).click();
    }
    report.phone = {};
    async function phoneFits(name){
      const geometry = await page.evaluate(()=>{
        const content=document.querySelector('.app-content');
        return {viewportWidth:window.innerWidth,documentWidth:document.documentElement.scrollWidth,
          contentWidth:content.scrollWidth,contentClientWidth:content.clientWidth,contentScrollLeft:content.scrollLeft};
      });
      report.phone[name]=geometry;
      assert.ok(geometry.documentWidth<=geometry.viewportWidth+1,`${name}: the document must fit the phone viewport`);
      assert.ok(geometry.contentWidth<=geometry.contentClientWidth+1,`${name}: page content must not overflow horizontally`);
      assert.ok(Math.abs(geometry.contentScrollLeft)<=1,`${name}: page actions must not pan content off screen`);
    }
    await phoneRoute('Live view');
    await page.waitForFunction(()=>{
      const tile=document.querySelector('.live-tile'),v=tile?.querySelector('video');
      return tile?.dataset.playerState==='playing'&&v&&v.videoWidth>0&&v.readyState>=2&&!v.paused
        &&(v.getVideoPlaybackQuality?.().totalVideoFrames||0)>=3;
    },null,{timeout:30000});
    await phoneFits('live');
    const phoneVideo=await page.locator('.live-tile').boundingBox();
    assert.ok(phoneVideo.width>=330,'Phone layout must preserve usable video width');
    assert.equal(await page.locator('.live-tile .tile-state').count(),0,'Decoded phone playback must clear its connecting overlay');
    await page.screenshot({path:path.join(output,'mobile-live-workbench.png')});
    report.checks.push('Phone live view fits 390px and clears the connecting overlay after decoding real video');
    await phoneRoute('Alarms');
    await page.locator('.alarm-actions-panel').waitFor();
    await phoneFits('alarmsBeforeAction');
    await page.getByRole('button',{name:'Recording status',exact:true}).first().click();
    await page.getByText('Event recording ready',{exact:true}).waitFor();
    const captureSummary=page.locator('.capture-summary');
    await captureSummary.scrollIntoViewIfNeeded();
    await phoneFits('alarmsAfterAction');
    const captureBounds=await captureSummary.boundingBox();
    report.phone.captureBounds=captureBounds;
    assert.ok(captureBounds.x>=-1&&captureBounds.x+captureBounds.width<=391,'The whole event recording summary must remain inside the phone viewport');
    await page.screenshot({path:path.join(output,'mobile-alarm-workbench.png')});
    report.checks.push('Phone alarm actions keep the page within 390px and show the complete real event recording summary');
    await phoneRoute('AI rules');
    await page.getByText('Model ready',{exact:true}).waitFor();
    await phoneFits('aiRules');
    await page.locator('.ai-page').getByRole('button',{name:'Review recording',exact:true}).first().click();
    await page.locator('.timeline-segment').first().waitFor();
    await phoneFits('linkedPlayback');
    report.checks.push('Phone AI rules open linked recorded footage without horizontal page overflow');
    assert.deepEqual(report.pageErrors, [], 'Workbench must have no unhandled browser errors');
    report.success = true;
    report.browser = await browser.version();
    fs.writeFileSync(path.join(output, 'ui-media-result.json'), JSON.stringify(report, null, 2));
    process.stdout.write(JSON.stringify(report) + '\n');
  } catch (error) {
    report.error = sanitize(error.message || error);
    await diagnostics();
    if (page) await page.screenshot({path: path.join(output, 'workbench-failure.png')}).catch(() => {});
    fs.writeFileSync(path.join(output, 'ui-media-result.json'), JSON.stringify(report, null, 2));
    process.stderr.write(JSON.stringify(report) + '\n');
    process.exitCode = 1;
  } finally {await browser.close();}
})().catch(error => {process.stderr.write(`Workbench media acceptance could not start: ${error.message}\n`); process.exitCode = 1;});
