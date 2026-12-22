package com.streamify.app.data

// Compatibility helper for standalone player fixtures; multiview uses acknowledged native commands.
fun multiWatchAudioUpdate(audible: Boolean) = "window.__streamifySetAudible?.($audible).catch(() => {});"
fun multiWatchAudioScript(audible: Boolean) = """
(() => {
  if (window.__streamifyAudioInstalled) return;
  window.__streamifyAudioInstalled = true;
  let audible = $audible;
  let nextRequest = 0;
  const pending = new Map();
  const proto = HTMLMediaElement.prototype;
  const muted = Object.getOwnPropertyDescriptor(proto, 'muted');
  if (!muted || !muted.set || !muted.get) return;
  Object.defineProperty(proto, 'muted', {configurable:true, get:muted.get,
    set(value) { muted.set.call(this, audible ? value : true); }});
  const apply = () => document.querySelectorAll('video,audio').forEach(v => {
    if (muted.get.call(v) !== !audible) muted.set.call(v, !audible);
  });
  window.__streamifySetAudible = async value => {
    audible = value === true; apply();
    const acknowledgements = [];
    for (let i=0; i<frames.length; i++) {
      const child = frames[i], requestID = String(++nextRequest);
      acknowledgements.push(new Promise((resolve, reject) => {
        const timer = setTimeout(() => { pending.delete(requestID); reject(new Error('Audio frame did not acknowledge')); }, 1500);
        pending.set(requestID, {child, finish: ok => { clearTimeout(timer); pending.delete(requestID); ok ? resolve() : reject(new Error('Audio frame failed')); }});
        child.postMessage({streamifyAudio:true, audible, requestID}, '*');
      }));
    }
    const results = await Promise.allSettled(acknowledgements);
    if (results.some(result => result.status === 'rejected')) throw new Error('Audio frame did not acknowledge');
    return true;
  };
  window.addEventListener('message', e => {
    if (e.data?.streamifyAudioAck === true) {
      const request = pending.get(e.data.requestID);
      if (request && e.source === request.child) request.finish(e.data.ok === true);
      return;
    }
    if (e.source !== window && e.source !== parent) return;
    if (e.data?.streamifyAudio !== true || typeof e.data.audible !== 'boolean' || typeof e.data.requestID !== 'string') return;
    const source = e.source, requestID = e.data.requestID;
    window.__streamifySetAudible(e.data.audible).then(
      () => source.postMessage({streamifyAudioAck:true, requestID, ok:true}, '*'),
      () => source.postMessage({streamifyAudioAck:true, requestID, ok:false}, '*'));
  });
  document.addEventListener('play', apply, true);
  document.addEventListener('volumechange', () => { if (!audible) apply(); }, true);
  new MutationObserver(apply).observe(document, {childList:true, subtree:true});
  apply();
  // A provider can create/navigate its actual media iframe after the
  // main document finishes. Re-enter the native serial mute barrier;
  // never let a late frame unmute itself independently.
  window.streamifyAudioBridge?.postMessage(JSON.stringify({ready:true}));
})();
""".trimIndent()
