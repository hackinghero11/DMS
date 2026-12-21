import {chromium} from '@playwright/test';
import {readFileSync} from 'node:fs';
const {owner,org}=JSON.parse(readFileSync('.env.demo-users'));
const browser=await chromium.launch();
try{
 const page=await browser.newPage({baseURL:'http://127.0.0.1:18088'});
 await page.goto('/login');
 await page.getByLabel('Email').fill(owner.email);
 await page.getByLabel('Password').fill(owner.password);
 await page.getByRole('button',{name:'Sign in'}).click();
 await page.waitForURL('**/dashboard');
 await page.goto(org+'/files');
 await page.getByText('Research brief.txt',{exact:true}).first().waitFor();
 await page.getByText(/Your files use/).waitFor();
 for(const [width,height] of [[1366,840],[390,844]]){
   await page.setViewportSize({width,height});
   await page.evaluate(()=>document.fonts.ready);
   if(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth))throw Error('Horizontal overflow');
   await page.screenshot({path:'docs/screenshots/sprint8-'+width+'.png',animations:'disabled'});
 }
}finally{await browser.close()}
