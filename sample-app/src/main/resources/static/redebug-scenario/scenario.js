const output = document.getElementById('result');
async function query(suffixes) {
  const responses = await Promise.all(suffixes.map(suffix => fetch('./api' + suffix)));
  output.textContent = responses.map(response => response.status).join(' / ');
}
document.getElementById('query').onclick = () => query(['?delay=250', '?delay=10']);
document.getElementById('failure').onclick = () => query(['?fail=true', '?delay=120']);
query(['?delay=50', '?delay=100']);
