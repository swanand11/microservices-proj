import type { Point } from '../pages/analysisTypes'

export function LineChart({ points, color = '#62d9a5', label, referenceValue, markers = [] }: { points: Point[]; color?: string; label: string; referenceValue?: number; markers?: { date: string; value: number; label: string; kind: string }[] }) {
  if (points.length < 2) return <div className="analysis-empty">Historical series is unavailable for this selection.</div>
  const values = [...points.map(point => point.value), ...(referenceValue==null?[]:[referenceValue]), ...markers.map(marker=>marker.value)], min = Math.min(...values), max = Math.max(...values), span = max - min || 1
  const coords = values.map((value, index) => `${(index / (values.length - 1)) * 1000},${220 - ((value - min) / span) * 200}`).join(' ')
  const xFor=(date:string)=>{const index=points.findIndex(point=>point.date>=date);return index<0?1000:(Math.max(0,index)/(points.length-1))*1000}
  const yFor=(value:number)=>220-((value-min)/span)*200
  return <div className="analysis-chart"><svg viewBox="0 0 1000 240" role="img" aria-label={label} preserveAspectRatio="none">{[20,70,120,170,220].map(y=><line key={y} x1="0" x2="1000" y1={y} y2={y} stroke="#203129" strokeDasharray="4 6"/>)}<polyline points={coords} fill="none" stroke={color} strokeWidth="3" vectorEffect="non-scaling-stroke"/>{referenceValue!=null&&<><line x1="0" x2="1000" y1={yFor(referenceValue)} y2={yFor(referenceValue)} stroke="#f0c66e" strokeDasharray="8 6"/><text x="12" y={yFor(referenceValue)-5} fill="#f0c66e" fontSize="12">Average cost</text></>}{markers.map((marker,index)=><circle key={`${marker.date}-${index}`} cx={xFor(marker.date)} cy={yFor(marker.value)} r="6" fill={marker.kind==='BUY'?'#72dba7':'#e89a80'}><title>{marker.label}</title></circle>)}</svg><div className="analysis-chart-labels"><span>{points[0].date}</span><span>{points.at(-1)?.date}</span></div></div>
}

export function MultiLineChart({ series, label }: { series: { name: string; points: Point[]; color: string }[]; label: string }) {
  const complete=series.filter(item=>item.points.length>1)
  if(complete.length<2)return <div className="analysis-empty">Portfolio and benchmark history are not both available.</div>
  const values=complete.flatMap(item=>item.points.map(point=>point.value)),min=Math.min(...values),max=Math.max(...values),span=max-min||1
  return <div className="analysis-chart"><svg viewBox="0 0 1000 240" role="img" aria-label={label} preserveAspectRatio="none">{[20,70,120,170,220].map(y=><line key={y} x1="0" x2="1000" y1={y} y2={y} stroke="#203129" strokeDasharray="4 6"/>)}{complete.map(item=>{const coords=item.points.map((point,index)=>`${(index/Math.max(1,item.points.length-1))*1000},${220-((point.value-min)/span)*200}`).join(' ');return <polyline key={item.name} points={coords} fill="none" stroke={item.color} strokeWidth="3" vectorEffect="non-scaling-stroke"><title>{item.name}</title></polyline>})}</svg><div className="analysis-chart-labels"><span>{complete[0].points[0].date}</span><span>{complete[0].points.at(-1)?.date}</span></div></div>
}
