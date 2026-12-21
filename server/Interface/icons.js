const paths={
 bluetooth:'M6 6l12 12-6 4V2l6 4L6 18',
 scan:'M8 3H5a2 2 0 0 0-2 2v3m0 8v3a2 2 0 0 0 2 2h3m8 0h3a2 2 0 0 0 2-2v-3M16 3h3a2 2 0 0 1 2 2v3M3 12h18M8 7v2m4-2v2m4-2v2m-8 6v2m4-2v2m4-2v2',
 home:'M3 21h18M5 21V4q0-1 1-1h8q1 0 1 1v17m0-12h4q1 0 1 1v11M8 7h1m2 0h1M8 11h1m2 0h1M8 15h1m2 0h1M9 21v-3h2v3',
 table:'M3 5q0-2 2-2h14q2 0 2 2v14q0 2-2 2H5q-2 0-2-2ZM3 9h18M3 15h18M9 9v12',
 check:'M9 3h6v4H9z M9 5H6q-2 0-2 2v12q0 2 2 2h12q2 0 2-2V7q0-2-2-2h-3M8 14l3 3 5-6',
 more:'M5 12a1 1 0 1 0 0 .1M12 12a1 1 0 1 0 0 .1M19 12a1 1 0 1 0 0 .1',
 edit:'M14 5l5 5M4 20l5-1L21 7q1-1 0-2l-2-2q-1-1-2 0L5 15zM14 20h7',
 forward:'M9 5l7 7-7 7',back:'M15 5l-7 7 7 7',down:'M6 9l6 6 6-6',plus:'M12 4v16M4 12h16',close:'M6 6l12 12M6 18 18 6',
 upload:'M12 3v13m-5-5 5 5 5-5M3 16v3q0 2 2 2h14q2 0 2-2v-3',
 share:'M12 15V2m-5 5 5-5 5 5M8 10H5q-1 0-1 2v7q0 2 2 2h12q2 0 2-2v-7q0-2-2-2h-2',
 print:'M6 8V3h12v5M6 17H3V9h18v8h-3M6 14h12v7H6zM17 11h1',
 panel:'M5 2.5h14a1 1 0 0 1 1 1v17a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-17a1 1 0 0 1 1-1zM8 6h8v5H8zM8 15h.1m3 0h.1m3 0h.1M8 18h.1m3 0h.1m3 0h.1',
 hub:'M3 5h18v6H3zM3 13h18v6H3zM7 8h.1M7 16h.1M12 8h5M12 16h5',
 magic:'M3 20l2 1 13-13-3-3L2 18zM12 8l3 3M6 2v6M3 5h6m9 9v6m-3-3h6m-2-15v2m-1-1h2',
 search:'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0M15 15l6 6',tick:'M4 12l5 5L20 6',
 bin:'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7',
 file:'M6 2h8l5 5v15H5V2zM14 2v6h5M9 12h6M9 16h4',
 warn:'M11 4q1-2 2 0l9 16H2zM12 9v4m0 3v.4',
 moon:'M20 15A9 9 0 0 1 9 3a9.3 9.3 0 1 0 11 12z',group:'M3 4h7v7H3zM14 4h7v7h-7zM3 15h7v6H3zM14 15h7v6h-7z',
 folder:'M3 5h7l2 3h9v12H3z',refresh:'M4 9a8 8 0 1 1 0 6M4 3v6h6',
 info:'M12 21a9 9 0 1 1 0-18 9 9 0 1 1 0 18M12 11v5M12 7.5v.3'};
function ico(n){return '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="'+paths[n]+'"/></svg>';}
function skyline(){
 let inner='';
 for(let [x,y,w,h] of [[9,92,49,90],[132,49,59,135],[48,27,77,158]]){
  let pattern='';
  for(let a=0;a<4;a++)for(let b=0;b<10;b++)pattern+='<rect x="'+(6+a*w/4)+'" y="'+(10+b*15)+'" width="'+(w/8)+'" height="8" fill="'+((a+3*b)%7===0?'#b3daff':'#84b7ff')+'" fill-opacity="'+((a+3*b)%7===0?.58:.12)+'"/>';
  inner+='<g transform="translate('+x+' '+y+')"><path fill="#2665de" d="M0 0L'+w+' 0V'+h+'H0Z"/><g transform="skewY(-13)">'+pattern+'</g><path fill="#1642a9" d="M'+w+' 0l25 15v'+h+'l-25 -15z"/><path d="M'+(w+6)+' 8v125m6-121v125m6-122v125M0 0v-5h'+w+'l25 15v5" fill="none"/></g>';
 }
 return '<svg class="art" aria-hidden="true" viewBox="0 0 215 196"><defs><linearGradient id="fade" x2="0" y2="1"><stop offset="0" stop-color="white"/><stop offset=".57" stop-color="white"/><stop offset="1" stop-color="black"/></linearGradient><mask id="f"><rect width="215" height="196" fill="url(#fade)"/></mask></defs><g mask="url(#f)" stroke="#cce4ff" stroke-width=".8"><path stroke-opacity=".25" d="M0 47h215M0 97h215M0 147h215M20 0v196M70 0v196M120 0v196M170 0v196"/><g transform="translate(0 31) skewY(-13)">'+inner.replaceAll('skewY(-13)','')+'</g></g></svg>';
}
