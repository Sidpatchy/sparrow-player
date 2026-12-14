// Keep decoded transitions on the audio clock. Large or unsupported streams retain
// progressive HTML media playback, with an already-open element for the next track.
class SparrowAudioTimeline {
  constructor(event) {
    this.event = event;
    this.volume = 0.8;
    this.paused = true;
    this.previousEnd = 0;
  }

  async open(url, streamUrl, position, streamOffset, seekElement, duration) {
    this.clear();
    const clip = this.current = {url, streamUrl, position, duration, token: 0};
    const prepared = globalThis.sparrowOffline?.prepared?.(url);
    this.paused = false;
    const Context = globalThis.AudioContext || globalThis.webkitAudioContext;
    if (Context) {
      try {
        if (!this.context) {
          this.context = new Context();
          this.master = this.context.createGain();
          this.master.gain.value = this.volume;
          this.master.connect(this.context.destination);
        }
        if (await this.resumeContext() && this.current === clip && this.canDecode(clip)) {
          clip.buffer = prepared || await this.decode(clip, 3000);
        }
      } catch (_) {
        // Media elements still work if the browser cannot start an audio context.
        if (!this.master) this.context = null;
      }
    }
    if (this.current !== clip) return;
    if (clip.buffer && position < clip.buffer.duration) {
      this.startVoice(clip, this.context.currentTime, position, 1);
      this.event("playing");
    } else {
      clip.buffer = null;
      clip.offset = streamOffset;
      const element = this.makeElement(clip);
      if (seekElement && position > 0) element.currentTime = position;
      await element.play();
    }
  }

  canDecode(clip) {
    // Limit the two decoded buffers on phones and keep long recordings streamable.
    return clip.duration <= 360;
  }

  async resumeContext() {
    if (this.context.state === "running") return true;
    let timer;
    try {
      return await Promise.race([
        this.context.resume().then(() => true, () => false),
        new Promise(resolve => { timer = setTimeout(() => resolve(false), 500); }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }

  async decode(clip, timeout) {
    const abort = clip.abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), timeout);
    try {
      const response = await fetch(clip.url, {signal: abort.signal});
      const limit = 64 * 1024 * 1024;
      if (!response.ok || Number(response.headers.get("content-length")) > limit) {
        abort.abort();
        return null;
      }
      const reader = response.body.getReader();
      let size = 0;
      const chunks = [];
      while (true) {
        const {done, value} = await reader.read();
        if (done) break;
        size += value.length;
        if (size > limit) {
          abort.abort();
          return null;
        }
        chunks.push(value);
      }
      const bytes = new Uint8Array(size);
      let offset = 0;
      for (const chunk of chunks) {
        bytes.set(chunk, offset);
        offset += chunk.length;
      }
      const buffer = await this.context.decodeAudioData(bytes.buffer);
      return abort.signal.aborted || buffer.length * buffer.numberOfChannels * 4 > 144 * 1024 * 1024 ? null : buffer;
    } catch (_) {
      return null;
    } finally {
      clearTimeout(timer);
      if (clip.abort === abort) clip.abort = null;
    }
  }

  makeElement(clip) {
    if (clip.element) return clip.element;
    const element = clip.element = document.createElement("audio");
    element.preload = "auto";
    const sameOrigin = new URL(clip.streamUrl, document.baseURI).origin === location.origin;
    if (sameOrigin && this.context?.state === "running") {
      const node = this.context.createMediaElementSource(element);
      const gain = this.context.createGain();
      node.connect(gain);
      gain.connect(this.master);
      clip.graph = {node, gain};
    }
    this.level(clip, clip === this.current ? 1 : 0);
    for (const type of ["playing", "waiting", "stalled", "error", "ended"]) {
      element.addEventListener(type, () => {
        if (this.current !== clip || clip.element !== element) return;
        this.event(type);
        if (type === "ended") this.tick();
      });
    }
    element.src = clip.streamUrl;
    return element;
  }

  startVoice(clip, time, offset, level) {
    const gain = this.context.createGain();
    const node = this.context.createBufferSource();
    gain.gain.value = level;
    gain.connect(this.master);
    node.buffer = clip.buffer;
    node.connect(gain);
    clip.voice = {node, gain, time, offset};
    node.onended = () => { if (this.current === clip && clip.voice?.node === node) this.tick(); };
    node.start(time, offset);
  }

  stopVoice(clip) {
    if (!clip.voice) return;
    const {node, gain} = clip.voice;
    clip.voice = null;
    node.onended = null;
    node.stop();
    node.disconnect();
    gain.disconnect();
  }

  async prepare(url, token, fade, duration) {
    this.tick();
    this.clearNext();
    if (!url || !this.current) return;
    const clip = this.next = {url, streamUrl: url, token, fade, duration, offset: 0};
    if (this.context && this.canDecode(clip)) {
      const buffer = globalThis.sparrowOffline?.prepared?.(url) || await this.decode(clip, 15000);
      if (this.next !== clip || clip.element) return;
      clip.buffer = buffer;
    }
    if (!clip.buffer) this.makeElement(clip);
    this.schedule();
    this.startTimer();
  }

  schedule() {
    const outgoing = this.current;
    const incoming = this.next;
    if (!outgoing?.voice || !incoming?.buffer || incoming.voice) return;
    const end = outgoing.voice.time + outgoing.buffer.duration - outgoing.voice.offset;
    const remaining = end - this.context.currentTime;
    if (remaining <= 0) return;
    const fade = incoming.fade > 0 && remaining >= incoming.fade * 0.8
      ? Math.min(remaining, incoming.fade, incoming.buffer.duration / 2) : 0;
    const start = end - fade;
    this.startVoice(incoming, start, 0, fade > 0 ? 0 : 1);
    if (fade > 0) {
      const out = outgoing.voice.gain.gain;
      out.setValueAtTime(1, start);
      out.linearRampToValueAtTime(0, end);
      const into = incoming.voice.gain.gain;
      into.setValueAtTime(0, start);
      into.linearRampToValueAtTime(1, end);
    }
  }

  elapsed(clip) {
    if (clip.voice) {
      const {time, offset} = clip.voice;
      return Math.min(clip.buffer.duration, offset + Math.max(0, this.context.currentTime - time));
    }
    return (clip.offset || 0) + (clip.element?.currentTime || 0);
  }

  durationOf(clip) {
    return clip.buffer?.duration ?? ((clip.offset || 0) + (clip.element?.duration ?? NaN));
  }

  finished(clip) {
    return clip.voice ? this.elapsed(clip) >= clip.buffer.duration : !!clip.element?.ended;
  }

  tick() {
    const outgoing = this.current;
    const incoming = this.next;
    if (!outgoing || !incoming || this.paused) return;
    if (outgoing.voice && incoming.voice && incoming.liveStart == null) {
      if (this.finished(outgoing)) this.promote();
      return;
    }

    const end = this.durationOf(outgoing);
    const remaining = end - this.elapsed(outgoing);
    const ready = incoming.buffer || incoming.element?.readyState >= 3;
    if (incoming.liveStart == null && ready && incoming.fade > 0 &&
        remaining <= incoming.fade && remaining >= incoming.fade * 0.8) {
      incoming.liveStart = this.elapsed(outgoing);
      this.startIncoming(incoming, 0);
    }
    if (incoming.liveStart != null) {
      if (incoming.failed) {
        this.resetLiveFade();
      } else {
        const overlap = Math.min(this.elapsed(outgoing) - incoming.liveStart, this.elapsed(incoming));
        const ratio = Math.max(0, Math.min(1, overlap / (end - incoming.liveStart)));
        this.level(outgoing, 1 - ratio);
        this.level(incoming, ratio);
      }
    }
    if (this.finished(outgoing)) {
      if (incoming.element?.error && !incoming.buffer) {
        this.clearNext();
        return;
      }
      this.startIncoming(incoming, 1);
      this.promote();
    }
  }

  startIncoming(clip, gain) {
    if (clip.voice || clip.starting) return;
    if (clip.buffer && this.context.state === "running") {
      this.startVoice(clip, this.context.currentTime, 0, gain);
    } else {
      clip.abort?.abort();
      clip.buffer = null;
      const element = this.makeElement(clip);
      this.level(clip, gain);
      clip.starting = true;
      element.play().catch(() => { clip.failed = true; });
    }
  }

  level(clip, fraction) {
    if (clip.voice) clip.voice.gain.gain.value = fraction;
    if (clip.graph) clip.graph.gain.gain.value = fraction;
    else if (clip.element) clip.element.volume = fraction * this.volume;
  }

  resetLiveFade() {
    const clip = this.next;
    this.level(this.current, 1);
    clip.fade = 0;
    clip.liveStart = null;
    clip.starting = false;
    clip.failed = false;
    clip.element?.pause();
    if (clip.element) clip.element.currentTime = 0;
  }

  promote() {
    this.previousEnd = this.durationOf(this.current);
    this.dispose(this.current);
    this.current = this.next;
    this.next = null;
    this.level(this.current, 1);
    this.stopTimer();
    this.event("playing");
  }

  startTimer() {
    if (this.next?.fade > 0 && !this.next.voice && !this.timer)
      this.timer = setInterval(() => this.tick(), 20);
    this.tick();
  }

  stopTimer() {
    clearInterval(this.timer);
    this.timer = null;
  }

  async pause(paused) {
    this.paused = paused;
    const active = [this.current, this.next?.liveStart == null ? null : this.next].filter(Boolean);
    if (paused) {
      for (const clip of active) clip.element?.pause();
      if (this.context?.state === "running") await this.context.suspend();
    } else {
      if (active.some(clip => clip.voice || clip.graph) || this.next?.buffer || this.next?.graph)
        await this.resumeContext();
      for (const clip of active) if (clip.element) await clip.element.play();
    }
  }

  seek(seconds, allowElement) {
    const clip = this.current;
    if (!clip) return true;
    if (clip.voice) {
      this.stopVoice(clip);
      this.startVoice(clip, this.context.currentTime, Math.min(clip.buffer.duration, seconds), 1);
      return true;
    }
    if (!allowElement) return false;
    clip.element.currentTime = seconds;
    return true;
  }

  setVolume(value) {
    this.volume = value;
    if (this.master) this.master.gain.value = value;
    if (this.current) this.level(this.current, 1);
    this.tick();
  }

  sample() {
    this.tick();
    const clip = this.current;
    const element = clip?.element;
    const position = clip ? this.elapsed(clip) : 0;
    let buffered = 0;
    if (clip?.voice) buffered = clip.buffer.duration - position;
    else if (element) {
      const time = element.currentTime;
      for (let i = 0; i < element.buffered.length; i++) {
        if (time >= element.buffered.start(i) && time <= element.buffered.end(i)) {
          buffered = element.buffered.end(i) - time;
          break;
        }
      }
    }
    return {
      position, buffered, previousEnd: Number.isFinite(this.previousEnd) ? this.previousEnd : 0,
      token: clip?.token || 0,
      paused: this.paused || !clip || !!element?.paused,
      ended: !!clip && this.finished(clip),
      waiting: !!element && (element.seeking || element.readyState < 3) ||
        !!clip?.voice && this.context.state !== "running" && !this.paused,
      error: element?.error?.code || (clip?.failed ? 1 : 0),
      ready: element?.readyState ?? (clip?.voice ? 4 : 0),
    };
  }

  dispose(clip) {
    if (!clip) return;
    clip.abort?.abort();
    this.stopVoice(clip);
    if (clip.element) {
      const element = clip.element;
      clip.element = null;
      clip.graph?.node.disconnect();
      clip.graph?.gain.disconnect();
      clip.graph = null;
      element.pause();
      element.removeAttribute("src");
      element.load();
    }
  }

  clearNext() {
    this.stopTimer();
    this.dispose(this.next);
    this.next = null;
    const gain = this.current?.voice?.gain.gain;
    if (gain) {
      gain.cancelScheduledValues(this.context.currentTime);
      gain.setValueAtTime(1, this.context.currentTime);
    }
    if (this.current?.element) this.level(this.current, 1);
  }

  clear() {
    this.clearNext();
    this.dispose(this.current);
    this.current = null;
    this.paused = true;
    this.previousEnd = 0;
  }
}

globalThis.SparrowAudioTimeline = SparrowAudioTimeline;
