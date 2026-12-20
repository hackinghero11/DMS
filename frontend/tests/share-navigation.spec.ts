import { expect, test } from '@playwright/test';
import { randomUUID } from 'node:crypto';

test('switching share fragments in one tab discards the prior file and password', async ({page}) => {
  const fragment = () => randomUUID().replaceAll('-', '') + randomUUID().slice(-11);
  const first = fragment(), second = fragment();
  await page.route('**/api/v1/auth/csrf', route => route.fulfill({json:{token:randomUUID()}}));
  await page.route('**/api/v1/auth/refresh', route => route.fulfill({status:401}));
  await page.route('**/api/v1/shares/inspect', route => {
    const {token, password} = route.request().postDataJSON();
    const filename = token === first ? 'first.txt' : token === second && !password ? 'second.txt' : null;
    return filename ? route.fulfill({json:{filename,contentType:'text/plain',sizeBytes:5,allowDownload:true}})
      : route.fulfill({status:404});
  });
  const open = page.getByRole('button',{name:'Open shared file'});
  const password = page.getByLabel('Link password, if required');
  await page.goto('/share#'+first);
  await password.fill(randomUUID());
  await open.click();
  await expect(page.getByText('first.txt')).toBeVisible();
  await page.goto('/share#'+second);
  await expect(page.getByText('first.txt')).toHaveCount(0);
  await expect(password).toHaveValue('');
  expect(new URL(page.url()).hash).toBe('');
  await open.click();
  await expect(page.getByText('second.txt')).toBeVisible();
});
