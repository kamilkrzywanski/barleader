// SPDX-License-Identifier: Apache-2.0
const $ = selector => document.querySelector(selector);
const names = {
  QR_CODE: 'QR Code', MICRO_QR: 'Micro QR', DATA_MATRIX: 'Data Matrix', AZTEC: 'Aztec',
  PDF_417: 'PDF417', CODE_128: 'Code 128', CODE_39: 'Code 39', EAN_13: 'EAN-13',
  EAN_8: 'EAN-8', UPC_A: 'UPC-A', UPC_E: 'UPC-E',
  CODE_93: 'Code 93', ITF: 'ITF', CODABAR: 'Codabar', DATABAR: 'GS1 DataBar',
  DATABAR_LIMITED: 'DataBar Limited', DATABAR_EXPANDED: 'DataBar Expanded',
  RMQR: 'rMQR', MICRO_PDF417: 'MicroPDF417', MAXICODE: 'MaxiCode', TELEPEN: 'Telepen',
  DX_FILM_EDGE: 'DX film edge', ROYAL_MAIL: 'Royal Mail', JAPAN_POST: 'Japan Post'
};
const defaults = ['QR_CODE', 'MICRO_QR', 'DATA_MATRIX', 'AZTEC', 'PDF_417', 'CODE_128',
  'CODE_39', 'EAN_13', 'EAN_8', 'UPC_A', 'UPC_E'];
let formats = defaults;
const picker = $('#picker');
const choices = Object.keys(names).map(name => {
  const box = document.createElement('input');
  box.type = 'checkbox';
  box.value = name;
  const label = document.createElement('label');
  label.append(box, names[name]);
  $('#choices').append(label);
  return box;
});

function selected() {
  return choices.filter(box => box.checked).map(box => box.value);
}

function count() {
  const n = selected().length;
  $('#selection').textContent = n ? n + ' selected' : 'Select at least one format';
  $('#apply').disabled = n === 0;
}

function check(values) {
  for (const box of choices) box.checked = values.includes(box.value);
  count();
}

$('#count').textContent = formats.length + ' enabled';
$('#formats').onclick = () => {
  check(formats);
  picker.showModal();
};
$('#choices').onchange = count;
$('#defaults').onclick = () => check(defaults);
$('#every').onclick = () => check(Object.keys(names));
$('#none').onclick = () => check([]);
$('#cancel').onclick = () => picker.close();
$('#apply').onclick = () => {
  formats = selected();
  $('#count').textContent = formats.length + ' enabled';
  picker.close();
  if (file) scan(file);
};
$('#credits').onclick = () => $('#sources').showModal();
$('#close').onclick = () => $('#sources').close();

const canvas = $('canvas');
const hits = $('#hits');
const idle = 'Results will appear here';
let file, worker, job = 0, busy = false;

function message(text, total = 0, ms) {
  $('#results').classList.remove('idle');
  $('#message').classList.toggle('compact', total > 0);
  $('#status').textContent = text;
  $('#total').textContent = total;
  $('#time').textContent = ms === undefined ? '' : Math.round(ms) + ' ms';
  hits.replaceChildren();
}

function result({ format, text }) {
  const item = $('#result').content.firstElementChild.cloneNode(true);
  item.querySelector('b').textContent = names[format] ?? format;
  const value = item.querySelector('pre');
  value.textContent = text;
  const copy = item.querySelector('button');
  copy.onclick = async () => {
    const label = copy.querySelector('span');
    try {
      await navigator.clipboard.writeText(text);
      label.textContent = 'Copied';
      setTimeout(() => { label.textContent = 'Copy'; }, 1800);
    } catch {
      const range = document.createRange();
      range.selectNodeContents(value);
      const selection = getSelection();
      selection.removeAllRanges();
      selection.addRange(range);
      label.textContent = 'Copy manually';
    }
  };
  return item;
}

// Keep a small preview. The worker always reads the original file.
function preview(bitmap) {
  const scale = Math.min(1, 1500 / bitmap.width, 900 / bitmap.height);
  canvas.width = Math.max(1, Math.round(bitmap.width * scale));
  canvas.height = Math.max(1, Math.round(bitmap.height * scale));
  const ctx = canvas.getContext('2d');
  ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  ctx.scale(canvas.width / bitmap.width, canvas.height / bitmap.height);
  ctx.lineWidth = Math.max(2, Math.max(bitmap.width, bitmap.height) / 180);
  ctx.strokeStyle = '#ff4a18';
  $('#empty').hidden = true;
  $('#preview').hidden = false;
}

function show({ data }) {
  if (data.id !== job) return;
  busy = false;
  if (data.error) return message(data.error);
  const n = data.hits.length;
  message(n ? n + (n === 1 ? ' barcode found' : ' barcodes found')
    : 'No barcode found. Check the formats or try another mode.', n, data.ms);
  const ctx = canvas.getContext('2d');
  for (const hit of data.hits) {
    ctx.beginPath();
    for (const [x, y] of hit.corners) ctx.lineTo(x, y);
    ctx.closePath();
    ctx.stroke();
    hits.append(result(hit));
  }
}

function reset() {
  job++;
  // Do not queue new scans behind a long aggressive read.
  if (busy) {
    worker.terminate();
    worker = undefined;
    busy = false;
  }
  file = undefined;
  canvas.width = canvas.height = 0;
  $('#preview').hidden = true;
  $('#empty').hidden = false;
  message(idle);
  $('#results').classList.add('idle');
  for (const button of document.querySelectorAll('.photos button')) button.removeAttribute('aria-current');
}

async function scan(input, example = $('.photos [aria-current]')) {
  reset();
  const id = job;
  example?.setAttribute('aria-current', 'true');
  message('Reading image…');
  try {
    if (typeof input === 'string') {
      const response = await fetch(input);
      if (!response.ok) throw new Error();
      input = await response.blob();
    }
    if (id !== job) return;
    const bitmap = await createImageBitmap(input);
    try {
      if (id !== job) return;
      if (bitmap.width * bitmap.height > 32000000) return message('Choose a smaller image, up to 32 megapixels.');
      preview(bitmap);
    } finally {
      bitmap.close();
    }
  } catch {
    if (id === job) message('Could not open this image. Try a JPEG or PNG.');
    return;
  }
  file = input;
  const options = { mode: $('input[name="mode"]:checked').value, findAll: $('#all').checked, formats };
  function failed() {
    if (id !== job) return;
    busy = false;
    worker?.terminate();
    worker = undefined;
    message('Could not load the reader. Try again or reload the page.');
  }
  try {
    worker ??= new Worker(new URL('./worker.js', import.meta.url), { type: 'module' });
    worker.onmessage = show;
    worker.onerror = failed;
    worker.postMessage({ id, file, options });
    busy = true;
  } catch {
    failed();
  }
}

$('#settings').onchange = () => { if (file) scan(file); };
$('#choose').onclick = $('#replace').onclick = () => $('#file').click();
$('#clear').onclick = () => {
  reset();
  $('#choose').focus();
};
$('#file').onchange = event => {
  const input = event.target;
  if (input.files.length) scan(input.files[0], null);
  input.value = '';
};
for (const button of document.querySelectorAll('.photos button'))
  button.onclick = () => scan(button.querySelector('img').src, button);
addEventListener('paste', event => {
  const image = event.clipboardData?.files[0];
  if (image && !$('dialog[open]')) scan(image, null);
});
addEventListener('dragover', event => {
  event.preventDefault();
  if (!$('dialog[open]')) $('#view').classList.add('over');
});
addEventListener('dragleave', () => $('#view').classList.remove('over'));
addEventListener('drop', event => {
  event.preventDefault();
  $('#view').classList.remove('over');
  if (event.dataTransfer.files.length && !$('dialog[open]')) scan(event.dataTransfer.files[0], null);
});
reset();
