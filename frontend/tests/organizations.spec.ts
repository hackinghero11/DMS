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
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/dashboard$/);
}

test('creates, invites, switches, and administers organization members and hierarchy', async ({ page, browser }) => {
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
  } finally {
    await inviteeBrowser.close();
  }
});
