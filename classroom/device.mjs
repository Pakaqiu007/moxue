// Run only against the local development emulator with the instrumentation test listening.
import {system} from './protocol.js'
import net from 'node:net'
import {createInterface} from 'node:readline'
const reader=createInterface({input:process.stdin,terminal:false})
if(process.stdin.isTTY)process.stdin.setRawMode(true)
async function input(){
 console.log('ready')
 for await(const line of reader)return line.trim()
}
const key=process.env.DEEPSEEK_API_KEY||await input()
reader.close()
if(process.stdin.isTTY)process.stdin.setRawMode(false)
process.stdin.pause()
if(!key)throw Error('missing credential')
const sock=net.createConnection({host:'127.0.0.1',port:19421},()=>sock.write(JSON.stringify({key,system})+'\n'))
sock.setTimeout(9000,()=>sock.destroy())

