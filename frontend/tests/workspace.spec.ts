import { verifyRegistration } from './mailbox';
import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';

test('manages files with drag and drop, keyboard menus, selection and mobile navigation', async ({page}) => {
  test.setTimeout(90_000);
  page.setDefaultTimeout(9000);
  const shot = async (name: string) => {
    if (process.env.FOLIO_SCREENSHOTS !== '1') return;
    await page.mouse.move(0,0);
    await page.evaluate(() => document.fonts.ready);
    await page.screenshot({ path: '../docs/screenshots/' + name + '.png', animations: 'disabled' });
  };
  await page.setViewportSize({width:1320,height:840});
  await page.goto('/login');
  await expect(page.getByRole('heading',{name:'Sign in'})).toBeVisible();
  await shot('sign-in');
  const email = 'alex.' + randomUUID().slice(0,8) + '@example.test';
  const password = randomUUID();
  await page.goto('/register');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Register' }).click();
  await expect(page.getByRole('status')).toContainText('Registration submitted');
  await verifyRegistration(page, email, password);
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await page.getByRole('link', { name: 'Organizations' }).click();
  await page.getByRole('link', { name: 'Create organization' }).click();
  await page.getByLabel('Organization name').fill('Northstar Studio');
  await page.getByRole('button', { name: 'Create organization' }).click();
  await expect(page.getByText(email + ' · OWNER')).toBeVisible();
  await shot('people');
  await page.getByRole('link', { name: 'My files' }).click();

  const button = (name: string) => page.getByRole('button',{ name, exact:true });
  for (const folder of ['Brand assets','Client projects','Finance','Operations']) {
    await button('New folder').click();
    await page.getByLabel('New folder name').fill(folder);
    await button('Create folder').click();
    await expect(button('Open '+folder)).toBeVisible();
  }
  const transfer = await page.evaluateHandle(() => {
    const items = new DataTransfer();
    for (const name of ['Annual report.pdf','Brand guidelines.pdf','Campaign notes.txt','Design brief.txt','Kickoff agenda.txt','Project timeline.pdf']) {
      const pdf = name.endsWith('.pdf');
      items.items.add(new File([pdf ? '%PDF-1.4\n%%EOF' : 'Folio test notes'],name,{ type:pdf?'application/pdf':'text/plain' }));
    }
    const canvas = document.createElement('canvas');
    for (const name of ['Concept art.png','Office plan.png']) {
      items.items.add(new File([Uint8Array.from(atob(canvas.toDataURL().split(',')[1]), c => c.charCodeAt(0))],name,{type:'image/png'}));
    }
    return items;
  });
  await page.locator('main').dispatchEvent('drop',{dataTransfer:transfer});
  await expect(button('Actions for Annual report.pdf')).toBeVisible({timeout:15000});
  await expect(page.getByText('Upload complete.')).toBeHidden();
  await shot('files-desktop');
  await button('Details for Annual report.pdf').click({button:'right'});
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Enter');
  await expect(page.getByText('SHA-256')).toBeVisible();
  await page.keyboard.press('Escape');
  await button('Actions for Annual report.pdf').click();
  await button('Share').click();
  await page.getByLabel('Share with').selectOption('ORGANIZATION');
  await button('All current and future members').click();
  await shot('sharing');
  await page.keyboard.press('Escape');
  await button('list view').click();
  await button('Collapse sidebar').click();
  await button('Dark theme').click();
  await page.reload();
  await expect(button('Expand sidebar')).toBeVisible();
  await expect(button('list view')).toHaveAttribute('aria-pressed','true');
  await expect(button('Details for Annual report.pdf')).toBeVisible();
  await shot('files-dark');
  expect(await page.evaluate(() => Object.keys(localStorage).sort())).toEqual(['folio.sidebar','folio.theme','folio.view']);
  expect(await page.evaluate(() => sessionStorage.length)).toBe(0);
  await button('Light theme').click();
  await page.keyboard.press('Control+k');
  await expect(page.getByLabel('Search filenames')).toBeFocused();
  await page.getByLabel('Search filenames').fill('Campaign');
  await page.keyboard.press('Enter');
  await expect(button('Details for Campaign notes.txt')).toBeVisible();
  await expect(button('Details for Annual report.pdf')).toHaveCount(0);
  await button('Clear search').click();
  await button('grid view').click();
  await page.setViewportSize({width:390,height:844});
  await expect(button('Details for Annual report.pdf')).toBeVisible();
  await shot('files-mobile');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBeTruthy();
  await button('Open navigation').click();
  await expect(page.getByRole('link',{name:'Shared with me'})).toBeVisible();
  await page.keyboard.press('Escape');
  for (const name of ['Annual report.pdf','Brand guidelines.pdf']) await page.getByLabel('Select '+name).check();
  await button('Remove selected').click();
  await button('Confirm removal').click();
  await expect(page.getByText('Items removed.')).toBeVisible();
  await expect(button('Details for Annual report.pdf')).toHaveCount(0);
  await expect(button('Details for Brand guidelines.pdf')).toHaveCount(0);
  await expect(button('Details for Campaign notes.txt')).toBeVisible();
  await page.getByLabel('Select files on page').click();
  await button('Move selected').click();
  await button('Select Finance').click();
  await expect(page.getByRole('navigation',{name:'Destination folders'}).getByText('Finance')).toBeVisible();
  await button('Move here').click();
  await expect(page.getByText('Files moved.')).toBeVisible();
  await button('Open Finance').click();
  await expect(button('Details for Campaign notes.txt')).toBeVisible();
  await page.getByLabel('Choose a file').setInputFiles({name:'invalid.pdf',mimeType:'application/pdf',buffer:Buffer.from('not a pdf')});
  await expect(page.getByRole('alert')).toContainText('file type');
  await button('Account menu').click();
  await button('Sign out').click();
  await expect(page).toHaveURL(/login$/);
  await shot('sign-in-mobile');
});
