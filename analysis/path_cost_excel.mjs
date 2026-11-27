import fs from 'node:fs/promises';
import path from 'node:path';
import {createRequire} from 'node:module';
import {pathToFileURL} from 'node:url';
const [payloadFile,outputFile,packageRoot,previewDir]=process.argv.slice(2);
if(!payloadFile||!outputFile||!packageRoot) throw new Error('Expected payload, output and package root');
const require=createRequire(path.join(packageRoot,'cost-check-loader.cjs'));
const {Workbook,SpreadsheetFile}=await import(pathToFileURL(require.resolve('@oai/artifact-tool')).href);
const input=JSON.parse(await fs.readFile(payloadFile,'utf8'));
const wb=Workbook.create();const summary=wb.worksheets.add('Summary');
for(const item of input.datasets) wb.worksheets.add(item.name);
const dark='#243B53';
// Apply the standard typeface and hide grid lines across the specified report range.
function baseStyle(sheet,range){sheet.showGridLines=false;sheet.getRange(range).format.font={name:'Arial',size:10};}
// Format the column headings so long audit labels wrap within the header row.
function header(sheet,range){const r=sheet.getRange(range);r.format.fill=dark;r.format.font={bold:true,color:'#FFFFFF',name:'Arial',size:10};r.format.wrapText=true;r.format.rowHeight=36;}
const titles=['Dataset','Graph','CH graph','Algorithms checked','Pairs','Match','Cost mismatch','Missing measurements','Reachability mismatch','Endpoint mismatch','All unreachable','Missing cost'];
summary.getRange('A2').values=[['Path-cost agreement']];summary.getRange('A2').format.font={bold:true,size:15};
summary.getRange('A3:D3').values=[['Absolute tolerance',input.tolerance,'Inclusive; every algorithm pair must agree.',null]];
summary.getRange('A4').values=[['Unreachable or missing results are counted separately, not as matching costs.']];
summary.getRange('A5').values=[['Snapshot of saved results. Rerun the checker after changing measurements or tolerance.']];
summary.getRange('A7:L7').values=[titles];header(summary,'A7:L7');
let sr=8;
for(const item of input.datasets){
  console.log(`Writing ${item.dataset}: ${item.rows.length} pair checks`);
  const sh=wb.worksheets.getItem(item.name);const n=item.rows.length;const last=n+4;
  baseStyle(sh,`A1:O${last}`);
  sh.getRange('A1').values=[[`${item.dataset} — path-cost checks`]];sh.getRange('A1').format.font={bold:true,size:14};
  sh.getRange('A2').values=[['Source: '+item.sources.join('; ')]];
  sh.getRange('A3').values=[['Differences are absolute; Match means difference <= '+input.tolerance+'. CH is compared only to its own base graph.']];
  sh.getRange('A4:O4').values=[input.headers];header(sh,'A4:O4');
  for(let offset=0;offset<n;offset+=2000){const rows=item.rows.slice(offset,offset+2000);sh.getRangeByIndexes(4+offset,0,rows.length,15).values=rows;}
  sh.getRange(`A4:B${last}`).format.columnWidth=43;
  sh.getRange(`C4:C${last}`).format.columnWidth=10;
  sh.getRange(`D4:I${last}`).format.columnWidth=18;sh.getRange(`D5:I${last}`).setNumberFormat('0.000000');
  sh.getRange(`J4:M${last}`).format.columnWidth=23;
  sh.getRange(`N4:O${last}`).format.columnWidth=18;
  sh.getRange(`C5:C${last}`).setNumberFormat('0');
  sh.freezePanes.freezeRows(4);sh.freezePanes.freezeColumns(3);
  sh.getRange(`M5:M${last}`).conditionalFormats.addCustom('OR($M5="Cost mismatch",$M5="Reachability mismatch",$M5="Endpoint mismatch")',{fill:'#FDE8E7',font:{color:'#A61B1B'}});
  sh.getRange(`M5:M${last}`).conditionalFormats.addCustom('OR($M5="Missing measurements",$M5="Missing cost")',{fill:'#FFF1CE',font:{color:'#8A5700'}});
  const table=sh.tables.add(`A4:O${last}`,true,'Checks'+item.name.replaceAll(' ',''));table.showFilterButton=true;
  for(const group of item.summary){
    const first=group.start+5,end=first+group.count-1;
    summary.getRange(`A${sr}:E${sr}`).values=[[item.dataset,group.graph,group.ch_graph??'Not recorded',group.methods,group.count]];
    summary.getRange(`F${sr}:L${sr}`).formulas=[input.statuses.map(status=>`=COUNTIFS('${item.name}'!$M$${first}:$M$${end},"${status}")`)];
    sr++;
  }
}
baseStyle(summary,`A7:L${sr}`);
summary.getRange(`A7:A${sr}`).format.columnWidth=12;
summary.getRange(`B7:C${sr}`).format.columnWidth=43;
summary.getRange(`D7:D${sr}`).format.columnWidth=23;
summary.getRange(`E7:L${sr}`).format.columnWidth=15;summary.getRange(`E8:L${sr}`).setNumberFormat('#,##0');
header(summary,'A7:L7');summary.freezePanes.freezeRows(7);summary.freezePanes.freezeColumns(2);
summary.getRange(`G8:J${sr-1}`).conditionalFormats.add('cellIs',{operator:'greaterThan',formula:'0',format:{fill:'#FDE8E7',font:{color:'#A61B1B'}}});
summary.getRange(`L8:L${sr-1}`).conditionalFormats.add('cellIs',{operator:'greaterThan',formula:'0',format:{fill:'#FDE8E7',font:{color:'#A61B1B'}}});
summary.getRange(`D${sr}`).values=[['Total']];
summary.getRange(`E${sr}:L${sr}`).formulas=[['E','F','G','H','I','J','K','L'].map(c=>`=SUM(${c}8:${c}${sr-1})`)];
summary.getRange(`D${sr}:L${sr}`).format.font={bold:true};
await wb.recalculate();
const observed=summary.getRange(`F${sr}:L${sr}`).values[0];
const expected=input.statuses.map(s=>input.totals[s]??0);
if(JSON.stringify(observed)!==JSON.stringify(expected)) throw new Error('Excel counters differ from independent Python checks: '+JSON.stringify({observed,expected}));
console.log('Verified totals: '+JSON.stringify(observed));
if(previewDir){await fs.mkdir(previewDir,{recursive:true});for(const name of ['Summary',...input.datasets.map(x=>x.name)]){const preview=await wb.render({sheetName:name,range:name==='Summary'?'A1:L12':'C1:O10',scale:1,format:'png'});await fs.writeFile(path.join(previewDir,name.replaceAll(' ','_')+'.png'),new Uint8Array(await preview.arrayBuffer()));}}
await fs.mkdir(path.dirname(outputFile),{recursive:true});
const output=await SpreadsheetFile.exportXlsx(wb);await output.save(outputFile);
console.log('Excel report saved: '+outputFile);
