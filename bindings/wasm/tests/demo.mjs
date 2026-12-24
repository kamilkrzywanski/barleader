// SPDX-License-Identifier: Apache-2.0
// Load the exact subdirectory that will be deployed, including its module worker.
export async function checkDemo() {
  const frame = document.createElement('iframe');
  frame.src = '../target/pages/index.html';
  const loaded = new Promise(resolve => { frame.onload = resolve; });
  document.body.append(frame);
  await loaded;
  const get = selector => frame.contentDocument.querySelector(selector);
  const click = selector => get(selector).click();
  async function expect(text) {
    for (let i = 0; i < 300 && !get('#time').textContent; i++)
      await new Promise(resolve => setTimeout(resolve, 50));
    if (!get('#time').textContent || (get('#hits pre')?.textContent ?? '') !== text)
      throw new Error('Demo expected "' + text + '", got ' + get('#results').innerText);
  }

  try {
    const expected = ['VERSION 2 8CM', '8002205319804', '24I44', 'This is a real world Aztec barcode test.'];
    for (const [i, text] of expected.entries()) {
      click('.photos button:nth-child(' + (i + 1) + ')');
      await expect(text);
    }
    // Exclude the current picture's format, then restore the default set.
    click('#formats');
    click('#none');
    if (!get('#apply').disabled) throw new Error('The demo allows an empty format filter');
    click('input[value="ITF"]');
    click('#apply');
    await expect('');
    click('#formats');
    click('#defaults');
    click('#apply');
    await expect(expected[3]);
    click('#clear');
    if (get('#hits li') || !get('#preview').hidden) throw new Error('Clear kept a result');
    return true;
  } finally {
    frame.remove();
  }
}
