const task = await taskSpace('ntu-kebiao payment verification');
const page = (await task.pages())[0];
console.log('SPACE=' + task.spaceId);
for (const url of ['https://pay.ntu.edu.cn/scard'+'recharge'+'5118'+'Z0'+'10','https://pay.ntu.edu.cn/elecdetails5118E017','https://card.ntu.edu.cn/home/openHomePage','http://ecard.ntu.edu.cn/webportal/ykt/query']) {
  try {
    await page.goto(url, {timeout: 20000});
    const result = await page.evaluate(() => ({url:location.href,title:document.title,text:(document.body?.innerText || '').replace(/\s+/g,' ').slice(0,300)}));
    console.log(JSON.stringify({target:url,...result}));
  } catch (err) { console.log(JSON.stringify({target:url,error:String(err).slice(0,180)})); }
}
