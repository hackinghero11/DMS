import { readFile } from 'node:fs/promises';
import { verifyRegistration } from './mailbox';
import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';

test('explores folders, uploads, moves, downloads, and archives versioned files', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(window, 'showSaveFilePicker', { configurable: true, value: undefined });
  });
  const email = randomUUID() + '@example.test';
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
  await page.getByLabel('Organization name').fill('Browser documents');
  await page.getByRole('button', { name: 'Create organization' }).click();
  await page.getByRole('link', { name: 'My files' }).click();

  await page.getByLabel('New folder name').fill('Projects');
  await page.getByRole('button', { name: 'Create folder' }).click();
  await page.getByRole('button', { name: 'Open Projects' }).click();
  await expect(page.getByRole('navigation', { name: 'Folder breadcrumbs' }).getByRole('button', { name: 'Projects' })).toBeVisible();
  await page.getByLabel('New folder name').fill('Reports');
  await page.getByRole('button', { name: 'Create folder' }).click();
  await page.getByRole('button', { name: 'Open Reports' }).click();
  await expect(page.getByRole('navigation',{name:'Folder breadcrumbs'}).getByRole('button',{name:'Reports'})).toHaveAttribute('aria-current','location');

  const bytes = 'Identical through either storage provider\n';
  await page.getByLabel('Choose a file').setInputFiles({ name: 'summary.txt', mimeType: 'text/plain', buffer: Buffer.from(bytes) });
  await page.getByRole('button', { name: 'Upload', exact: true }).click();
  await expect(page.getByText('Upload complete.')).toBeVisible();
  const documents = page.getByRole('region', { name: 'Documents' });
  await documents.getByRole('button', { name: 'Metadata' }).click();
  await expect(page.getByText('SHA-256', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Close action' }).click();
  await documents.getByRole('button', { name: 'Rename' }).click();
  await page.getByLabel('New name').fill('final.txt');
  await page.getByRole('button', { name: 'Save name' }).click();
  await expect(documents.getByText('final.txt', { exact: true })).toBeVisible();

  await documents.getByRole('button', { name: 'Move' }).click();
  await page.getByRole('button', { name: 'Move here' }).click();
  const crumbs = page.getByRole('navigation', { name: 'Folder breadcrumbs' });
  await crumbs.getByRole('button', { name: 'Root' }).click();
  await page.getByLabel('Search filenames').fill('FINAL');
  await page.getByRole('button', { name: 'Search', exact: true }).click();
  await expect(documents.getByText('final.txt', { exact: true })).toBeVisible();
  const downloadEvent = page.waitForEvent('download');
  await documents.getByRole('button', { name: 'Download' }).click();
  const download = await downloadEvent;
  expect(download.suggestedFilename()).toBe('final.txt');
  expect(await readFile((await download.path())!, 'utf8')).toBe(bytes);
  await documents.getByRole('button',{ name:'Version history' }).click();
  await page.getByLabel('New version file').setInputFiles({ name:'revision.txt',mimeType:'text/plain',buffer:Buffer.from('Second edition') });
  await page.getByRole('button',{ name:'Upload version' }).click();
  await expect(page.getByRole('button',{name:'Download version 2'})).toBeVisible();
  await page.getByRole('button',{name:'Close action'}).click();
  page.once('dialog', dialog => dialog.accept());
  await documents.getByRole('button', { name: 'Archive' }).click();
  await expect(documents.getByText('final.txt', { exact: true })).toHaveCount(0);
});
