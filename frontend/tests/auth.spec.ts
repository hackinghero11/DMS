import { verifyRegistration, openEmail } from './mailbox';
import { randomUUID } from 'node:crypto';
import { expect, test } from '@playwright/test';

test('registers, signs in, restores across tabs, and signs out', async ({ page, context }) => {
  const email = `${randomUUID()}@example.test`;
  const password = randomUUID();
  await page.goto('/dashboard');
  await expect(page).toHaveURL(/\/login$/);

  await page.getByRole('link', { name: 'Create an account' }).click();
  await expect(page.getByRole('heading', {name:'Create an account'})).toBeVisible();
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Register' }).click();
  await expect(page.getByRole('status')).toContainText('Registration submitted');
  await verifyRegistration(page, email, password);

  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(randomUUID());
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('alert')).toContainText('Sign-in failed');
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page.getByRole('heading', { name: 'Dashboard' })).toBeVisible();
  await expect(page.getByText(email)).toBeVisible();

  const refreshCookie = (await context.cookies()).find((cookie) => cookie.name.endsWith('dms-refresh'));
  expect(Boolean(refreshCookie?.httpOnly && refreshCookie.sameSite === 'Strict')).toBe(true);
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);

  const secondTab = await context.newPage();
  // Exercise a CSRF mismatch before the server processes a refresh.
  await secondTab.route('**/api/v1/auth/refresh', route => route.fulfill({ status:403 }), { times:1 });
  await Promise.all([page.reload(), secondTab.goto('/dashboard')]);
  await expect(page.getByText(email)).toBeVisible();
  await expect(secondTab.getByText(email)).toBeVisible();
  await page.getByRole('button', { name: 'Check session' }).click();
  await expect(page.getByRole('status')).toContainText('Session expires');

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(/\/login$/);
  await expect(secondTab).toHaveURL(/\/login$/);
  await expect(secondTab.getByText(email)).toHaveCount(0);
  await secondTab.reload();
  await expect(secondTab).toHaveURL(/\/login$/);
  expect((await context.cookies()).some((cookie) => cookie.name.endsWith('dms-refresh'))).toBe(false);
});

test('resets a password through email and revokes a signed-in browser', async ({page, browser}) => {
  test.setTimeout(60_000);
  const email = randomUUID()+'@example.test';
  const password = randomUUID();
  const replacement = randomUUID();
  await page.goto('/register');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button',{name:'Register'}).click();
  await expect(page.getByRole('status')).toContainText('Registration submitted');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button',{name:'Sign in'}).click();
  await expect(page.getByRole('alert')).toContainText('Sign-in failed');
  await verifyRegistration(page,email,password);
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button',{name:'Sign in'}).click();
  await expect(page).toHaveURL(/dashboard$/);
  const recovery = await browser.newContext();
  try {
    const tab = await recovery.newPage();
    await tab.goto('/forgot-password');
    await tab.getByLabel('Email').fill(email);
    await tab.getByRole('button',{name:'Send reset link'}).click();
    await expect(tab.getByRole('status')).toContainText('inbox');
    await openEmail(tab,email,'reset-password');
    await tab.getByLabel('New password',{exact:true}).fill(replacement);
    await tab.getByLabel('Confirm new password').fill(replacement);
    await tab.getByRole('button',{name:'Reset password'}).click();
    await expect(tab.getByRole('status')).toContainText('updated');
    await openEmail(tab,email,'reset-password');
    await tab.getByLabel('New password',{exact:true}).fill(randomUUID());
    await tab.getByLabel('Confirm new password').fill(await tab.getByLabel('New password',{exact:true}).inputValue());
    await tab.getByRole('button',{name:'Reset password'}).click();
    await expect(tab.getByRole('alert')).toContainText('Could not confirm');
    await page.reload();
    await expect(page).toHaveURL(/login$/);
    await page.getByLabel('Email').fill(email);
    await page.getByLabel('Password').fill(replacement);
    await page.getByRole('button',{name:'Sign in'}).click();
    await expect(page).toHaveURL(/dashboard$/);
  } finally { await recovery.close(); }
});
