import { verifyRegistration } from './mailbox';
import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

async function signUp(page: Page, email: string) {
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
  await expect(page).toHaveURL(/\/dashboard$/);
}

test('creates, invites, switches, and administers organization members and hierarchy', async ({ page, browser }) => {
  test.setTimeout(120_000);
  page.setDefaultTimeout(12_000);
  const owner = randomUUID() + '@example.test';
  const invitee = randomUUID() + '@example.test';
  await signUp(page, owner);
  await page.getByRole('link', { name: 'Organizations' }).click();
  await page.getByRole('link', { name: 'Create organization' }).click();
  await page.getByLabel('Organization name').fill('North operation');
  await page.getByRole('button', { name: 'Create organization' }).click();
  await expect(page.getByRole('heading', { name: 'North operation' })).toBeVisible();
  const north = page.url();
  await page.getByLabel('Invite email').fill(invitee);
  await page.getByRole('button', { name: 'Create invitation' }).click();
  await expect(page.getByLabel('Invitation code')).toBeVisible();
  const code = await page.getByLabel('Invitation code').inputValue();

  const inviteeBrowser = await browser.newContext();
  try {
    const other = await inviteeBrowser.newPage();
    other.setDefaultTimeout(12_000);
    await signUp(other, invitee);
    await other.goto(north);
    await expect(other.getByRole('alert')).toContainText('unavailable');
    await other.goto('/organizations/join');
    await other.getByLabel('Invitation code').fill(code);
    await other.getByRole('button', { name: 'Accept invitation' }).click();
    await expect(other.getByText('Your role: MEMBER')).toBeVisible();
    await expect(other.getByRole('button', { name: 'Create invitation' })).toHaveCount(0);

    await page.getByRole('link', { name: 'Switch organization' }).click();
    await page.getByRole('link', { name: 'Create organization' }).click();
    await page.getByLabel('Organization name').fill('South operation');
    await page.getByRole('button', { name: 'Create organization' }).click();
    await expect(page.getByRole('heading', { name: 'South operation' })).toBeVisible();
    await page.getByRole('link', { name: 'Switch organization' }).click();
    await page.getByRole('link', { name: 'North operation' }).click();
    await page.getByRole('link',{name:'My files'}).click();
    await page.getByLabel('Choose a file').setInputFiles({ name:'minutes.txt',mimeType:'text/plain',buffer:Buffer.from('Meeting minutes') });
    await page.getByRole('button',{name:'Actions for minutes.txt'}).click();
    await page.getByRole('button',{name:'Share',exact:true}).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('button',{name:invitee}).click();
    // Simulate a grant originally saved by an API client with sub-second precision.
    const expiry = new Date(Date.now()+3600000).toISOString().slice(0,19)+'.123456Z';
    await page.route('**/permissions/USER/*', route => route.continue({
      postData: JSON.stringify({...route.request().postDataJSON(),expiresAt:expiry})
    }), {times:1});
    await dialog.getByRole('button',{name:'Save permissions'}).click();
    await expect(page.getByText(invitee+' · READ')).toBeVisible();
    await other.getByRole('link',{name:'My files'}).click();
    await other.getByRole('link',{name:'Shared with me'}).click();
    await expect(other.getByRole('heading',{name:'Shared with me'})).toBeVisible();
    await expect(other.getByText('minutes.txt',{exact:true})).toBeVisible();
    await other.getByRole('button',{name:'Actions for minutes.txt'}).click();
    await other.getByRole('button',{name:'Version history'}).click();
    await expect(other.getByRole('button',{name:'Download version 1'})).toBeVisible();
    await expect(other.getByRole('button',{name:'Upload version'})).toHaveCount(0);
    await dialog.getByRole('button',{name:'Edit permissions'}).click();
    await dialog.getByLabel('Rename and add content').check();
    const updated=page.waitForRequest(r=>r.method()==='PUT' && r.url().includes('/permissions/USER/'));
    await dialog.getByRole('button',{name:'Save permissions'}).click();
    expect((await updated).postDataJSON().expiresAt).toBe(expiry);
    await expect(dialog.getByText(invitee+' · READ, WRITE')).toBeVisible();
    await other.reload();
    await other.getByRole('button',{name:'Actions for minutes.txt'}).click();
    await expect(other.getByRole('button',{name:'Rename'})).toBeVisible();
    await expect(other.getByRole('button',{name:'Share',exact:true})).toHaveCount(0);
    await page.getByRole('button',{name:'Revoke access'}).click();
    await expect(dialog.getByText('No direct assignments on this page.')).toBeVisible();
    await other.keyboard.press('Escape');
    await other.getByRole('button',{name:'Refresh workspace'}).click();
    await expect(other.getByRole('region',{name:'Documents'})).toContainText('No files shared here');
    await page.goto(north);
    await other.goto(north);
    await page.setViewportSize({width:390,height:844});
    await expect(page.getByRole('heading',{name:'North operation'})).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    const role = page.getByLabel('Role for ' + invitee);
    await role.selectOption('ADMIN');
    await page.locator('form').filter({ has: role }).getByRole('button', { name: 'Save role' }).click();
    await expect(page.getByText(invitee + ' · ADMIN')).toBeVisible();

    await page.getByRole('button', { name: 'Departments and teams' }).click();
    await page.getByLabel('New department name').fill('Engineering');
    await page.getByRole('button', { name: 'Create department' }).click();
    await page.getByRole('button', { name: 'Open Engineering' }).click();
    await page.getByLabel('New team name').fill('Platform');
    await page.getByRole('button', { name: 'Create team' }).click();
    await expect(page.getByRole('heading', { name: 'Platform' })).toBeVisible();
    await other.reload();
    await expect(other.getByText('Your role: ADMIN')).toBeVisible();
    await page.getByRole('link',{ name: 'Open explorer' }).click();
    await page.getByRole('button',{ name:'New folder' }).click();
    await page.getByLabel('New folder name').fill('Shared research');
    await page.getByRole('button', { name: 'Create folder' }).click();
    await page.getByRole('button',{ name:'Actions for Shared research' }).click();
    await page.getByRole('button', { name: 'Share', exact: true }).click();
    await dialog.getByLabel('Share with').selectOption('TEAM');
    await dialog.getByRole('button', { name: 'Engineering' }).click();
    await dialog.getByRole('button', { name: 'Platform' }).click();
    await dialog.getByRole('button', { name: 'Save permissions' }).click();
    await expect(dialog.getByText('Platform · READ')).toBeVisible();
    await other.getByRole('link', { name: 'My files' }).click();
    await other.getByRole('link', { name: 'Shared with me' }).click();
    const folders = other.getByRole('region', { name: 'Folders' });
    await expect(folders).toContainText('No folders here');
    await dialog.getByLabel('Share with').selectOption('ORGANIZATION');
    await dialog.getByRole('button', { name: 'All current and future members' }).click();
    await dialog.getByRole('button', { name: 'Save permissions' }).click();
    await expect(dialog.getByText('All organization members · READ')).toBeVisible();
    await other.reload();
    await folders.getByRole('button', { name: 'Open Shared research' }).click();
    await expect(other.getByRole('navigation', { name: 'Folder breadcrumbs' })).toContainText('Shared research');
    await expect(other.getByRole('button', { name: 'Upload', exact: true })).toHaveCount(0);
  } finally {
    await inviteeBrowser.close();
  }
});
