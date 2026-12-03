(() => {
  'use strict';
  const audioPattern = /\.(ncm|flac|mp3|m4a|aac|wav)$/i;
  const lyricPattern = /\.lrc$/i;
  const accompanimentPattern = /\.instrumental\.flac$/i;
  const maxFile = 100 * 1024 * 1024;
  const maxAccompaniment = 300 * 1024 * 1024;
  const folder = document.querySelector('#folder');
  const files = document.querySelector('#files');
  const list = document.querySelector('#song-list');
  const empty = document.querySelector('#empty');
  const message = document.querySelector('#message');
  const count = document.querySelector('#song-count');
  const upload = document.querySelector('#upload');
  let songs = [], lyrics = [], accompaniments = [], uploading = false, ignored = 0;
  const key = name => name.replace(/\.[^.]+$/, '').normalize('NFC').toLowerCase();

  function lyricFor(song) {
    const matchingSongs = songs.filter(s => key(s.file.name) === key(song.file.name));
    const matchingLyrics = lyrics.filter(f => key(f.name) === key(song.file.name));
    return matchingSongs.length === 1 && matchingLyrics.length === 1 ? matchingLyrics[0] : null;
  }
  function accompanimentFor(song) {
    const matchingSongs = songs.filter(s => key(s.file.name) === key(song.file.name));
    const matching = accompaniments.filter(f => key(f.name.replace(/\.instrumental(?=\.flac$)/i, '')) === key(song.file.name));
    return matchingSongs.length === 1 && matching.length === 1 ? matching[0] : null;
  }
  function songMeta(song) {
    const lyric = lyricFor(song);
    const ambiguous = lyrics.some(f => key(f.name) === key(song.file.name));
    let meta = lyric ? 'Matching lyrics' : ambiguous ? 'Ambiguous match; lyrics will not be imported' : 'No matching lyrics';
    if (accompanimentFor(song)) meta += ' · Includes computer-generated backing';
    const path = song.file.webkitRelativePath || '';
    return path.includes('/') ? `${meta} · ${path.slice(0, path.lastIndexOf('/'))}` : meta;
  }
  function refreshSummary() {
    count.textContent = songs.length ? `(${songs.length} songs)` : '';
    empty.hidden = songs.length > 0;
    folder.disabled = uploading;
    files.disabled = uploading;
    upload.disabled = uploading || !songs.some(s => s.state === 'pending' || s.state === 'error');
    upload.textContent = uploading ? 'Uploading' : songs.some(s => s.state === 'error') ? 'Upload pending songs' : 'Upload all';
    if (!uploading) {
      const matched = new Set(songs.map(lyricFor).filter(Boolean));
      const unmatched = lyrics.length - matched.size;
      const notes = [];
      if (ignored) notes.push(`Ignored ${ignored} unsupported files`);
      if (unmatched) notes.push(`${unmatched} lyric files have no unique song match and will not be uploaded`);
      const unmatchedAccompaniments = accompaniments.length - new Set(songs.map(accompanimentFor).filter(Boolean)).size;
      if (unmatchedAccompaniments) notes.push(`${unmatchedAccompaniments} backing files have no unique song match and will not be uploaded`);
      message.textContent = notes.join('; ');
    }
    for (const song of songs) {
      if (song.meta) song.meta.textContent = songMeta(song);
      if (song.remove) song.remove.disabled = uploading;
    }
  }
  function setState(song, state, text, value) {
    song.state = state;
    song.status.dataset.state = state;
    song.status.textContent = text;
    song.progress.hidden = value == null;
    if (value != null) {
      song.progress.value = value;
      song.progress.setAttribute('aria-label', `${song.file.name} upload progress`);
    }
  }
  function addRow(song) {
    const row = document.createElement('li'); row.className = 'song-row';
    const info = document.createElement('div');
    const title = document.createElement('div'); title.className = 'song-title'; title.textContent = song.file.name.replace(/\.[^.]+$/, '');
    const meta = document.createElement('div'); meta.className = 'song-meta'; song.meta = meta;
    const progress = document.createElement('progress'); progress.max = 100; progress.hidden = true; song.progress = progress;
    info.append(title, meta, progress);
    const actions = document.createElement('div'); actions.className = 'row-actions';
    const status = document.createElement('span'); status.className = 'row-state'; status.setAttribute('aria-live', 'polite'); song.status = status;
    const remove = document.createElement('button'); remove.type = 'button'; remove.className = 'remove'; remove.textContent = '×'; remove.setAttribute('aria-label', `Remove ${song.file.name}`); song.remove = remove;
    remove.addEventListener('click', () => { if (uploading) return; songs = songs.filter(s => s !== song); row.remove(); refreshSummary(); });
    actions.append(status, remove); row.append(info, actions); list.append(row);
    setState(song, 'pending', 'Pending', null);
  }
  function select(input) {
    if (uploading) return;
    const chosen = Array.from(input.files);
    if (!chosen.length) return;
    accompaniments = chosen.filter(f => accompanimentPattern.test(f.name));
    songs = chosen.filter(f => audioPattern.test(f.name) && !accompanimentPattern.test(f.name)).map(file => ({file, state:'pending'}));
    lyrics = chosen.filter(f => lyricPattern.test(f.name));
    ignored = chosen.length - songs.length - lyrics.length - accompaniments.length;
    list.replaceChildren();
    songs.forEach(addRow);
    refreshSummary();
    input.value = '';
  }
  folder.addEventListener('change', () => select(folder));
  files.addEventListener('change', () => select(files));
  async function send(song) {
    const lyric = lyricFor(song);
    const accompaniment = accompanimentFor(song);
    if (song.file.size > maxFile || (lyric && lyric.size > maxFile) || (accompaniment && accompaniment.size > maxAccompaniment)) {
      setState(song, 'error', 'Size limit exceeded', null); return;
    }
    const data = new FormData(); data.append('files', song.file, song.file.name);
    if (lyric) data.append('files', lyric, lyric.name);
    if (accompaniment) data.append('files', accompaniment, accompaniment.name);
    await new Promise(resolve => {
      const xhr = new XMLHttpRequest();
      xhr.open('POST', '/upload');
      xhr.upload.onprogress = event => {
        if (!event.lengthComputable) { setState(song, 'uploading', 'Uploading', 0); return; }
        const percentage = Math.min(100, Math.round(event.loaded * 100 / event.total));
        setState(song, 'uploading', `Uploading ${percentage}%`, percentage);
      };
      xhr.upload.onload = () => setState(song, 'processing', 'Processing on phone', 100);
      xhr.onload = () => {
        let result;
        try { result = JSON.parse(xhr.responseText); } catch (_) { result = null; }
        if (xhr.status < 200 || xhr.status >= 300 || !result || result.failed || result.added + result.reused !== 1) {
          setState(song, 'error', 'Import failed', null);
          song.status.title = result && result.message ? result.message : 'Check the phone import service and try again';
        } else {
          const text = result.conflicts ? 'Lyrics need attention' : result.reused ? 'Already in library' : 'Imported';
          setState(song, 'done', text, 100);
          song.status.title = result.message || '';
        }
        resolve();
      };
      xhr.onerror = xhr.onabort = () => { setState(song, 'error', 'Connection lost', null); song.status.title = 'Result unknown. You can retry; existing songs are deduplicated.'; resolve(); };
      setState(song, 'uploading', 'Uploading', 0);
      xhr.send(data);
    });
  }
  upload.addEventListener('click', async () => {
    if (uploading) return;
    uploading = true; refreshSummary();
    const queue = songs.filter(song => song.state === 'pending' || song.state === 'error');
    for (const song of queue) await send(song);
    uploading = false;
    const failed = songs.filter(song => song.state === 'error').length;
    refreshSummary();
    message.textContent = failed ? `Done. ${failed} songs failed; you can retry.` : 'All songs processed.';
  });
  window.addEventListener('beforeunload', event => { if (uploading) { event.preventDefault(); event.returnValue = ''; } });
  refreshSummary();
})();
