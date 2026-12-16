import { expect, type Page } from '@playwright/test';

export async function openEmail(page: Page, email: string, action: 'verify-email' | 'reset-password') {
  const mailbox = process.env.DMS_TEST_MAILBOX ?? 'http://127.0.0.1:8025';
  let fragment = '';
  await expect.poll(async () => {
    const search = await fetch(mailbox + '/api/v1/search?query=' + encodeURIComponent('to:' + email));
    if (!search.ok) return false;
    const { messages } = await search.json() as {messages: {ID:string; Subject:string}[]};
    const match = messages.find(m => m.Subject === (action==='verify-email' ? 'Verify your Folio email' : 'Reset your Folio password'));
    if (!match) return false;
    const message = await (await fetch(mailbox+'/api/v1/message/'+match.ID)).json() as {Text:string};
    const expectedOrigin = new URL(page.url()).origin;
    if (!message.Text.includes(expectedOrigin+'/'+action+'#')) return false;
    fragment = message.Text.match(new RegExp('/'+action+'#([A-Za-z0-9_-]{43})'))?.[1] ?? '';
    return Boolean(fragment);
  }, { timeout: 15000 }).toBe(true);
  await page.goto('/'+action+'#'+fragment);
}

export async function verifyRegistration(page: Page, email: string, password: string) {
  await openEmail(page,email,'verify-email');
  await page.getByLabel('Registration password').fill(password);
  await page.getByRole('button',{name:'Verify email'}).click();
  await expect(page.getByRole('status')).toContainText('Email verified');
  await page.getByRole('link',{name:'Back to sign in'}).click();
}
