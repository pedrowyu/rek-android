/* The static link works without JavaScript. Only trust stable releases of the official REK repository. */
(async()=>{try{
const res=await fetch("https://api.github.com/repos/pedrowyu/rek-android/releases/latest",{headers:{Accept:"application/vnd.github+json"},signal:AbortSignal.timeout(5000)});
if(!res.ok)return;const release=await res.json();const version=String(release.tag_name||"").match(/^v?(\d+\.\d+(?:\.\d+)?)$/)?.[1];
if(!version||release.draft||release.prerelease)return;
const base="https://github.com/pedrowyu/rek-android/releases/download/"+release.tag_name+"/";
const asset=(release.assets||[]).find(a=>typeof a.browser_download_url==="string"&&a.browser_download_url.startsWith(base)&&/\.apk$/i.test(a.name)&&!/(debug|test|alpha|beta)/i.test(a.name));
if(!asset)return;
document.querySelectorAll("[data-apk]").forEach(a=>a.href=asset.browser_download_url);
document.querySelectorAll("[data-version]").forEach(e=>e.textContent=version);
document.querySelectorAll("[data-release-status]").forEach(e=>e.textContent="Versão estável "+version);
if(Number(version.split(".")[0])>=3){document.querySelectorAll("[data-next-status]").forEach(e=>e.textContent=version+" · DISPONÍVEL");}
}catch{/* offline, rate limit or older browser: preserve verified fallback */}})();