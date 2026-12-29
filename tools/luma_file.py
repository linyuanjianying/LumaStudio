#!/usr/bin/env python3
"""Send one user-selected file to the on-device Luma MCP server. No third party deps.
Supply the token in a private terminal prompt or via the caller's secret input stream.
Do not pass tokens on the command line or in a chat message.
"""
import base64, json, getpass, sys, argparse, http.client, pathlib

class Luma:
    def __init__(self,token):
        self.headers={'Content-Type':'application/json','Accept':'application/json, text/event-stream','Authorization':'Bearer '+token}
        self.seq=0
        r=self.rpc('initialize',protocolVersion='2025-11-25',clientInfo={'name':'photo-file','version':'1.0'},capabilities={})
        if r.get('serverInfo',{}).get('name')!='LumaStudio': raise ValueError('请检查映简 MCP 服务')
        self.headers['MCP-Protocol-Version']=r['protocolVersion']
        self.rpc('notifications/initialized')
    def rpc(self,method,**params):
        self.seq+=1
        body={'jsonrpc':'2.0','method':method,'params':params}
        if not method.startswith('notifications/'): body['id']=self.seq
        c=http.client.HTTPConnection('127.0.0.1',18765,timeout=35)
        try:
            c.request('POST','/mcp',json.dumps(body,separators=(',',':')).encode(),self.headers)
            r=c.getresponse()
            if r.status==202: return None
            if r.status==401: raise ValueError('密钥不匹配，请核对映简 MCP 设置')
            if r.status!=200: raise ValueError('映简连接失败 HTTP '+str(r.status))
            if method=='initialize' and r.getheader('Mcp-Session-Id'):
                self.headers['Mcp-Session-Id']=r.getheader('Mcp-Session-Id')
            obj=json.loads(r.read(1048577))
            if 'error' in obj: raise ValueError(obj['error']['message'])
            if obj['id']!=self.seq: raise ValueError('响应序号不一致')
            return obj['result']
        finally: c.close()
    def tool(self,name,**args):
        r=self.rpc('tools/call',name=name,arguments=args)
        if r.get('isError'): raise ValueError(r['content'][0]['text'])
        return r
    def upload(self,raw,chunk=300*1024):
        if not 0<len(raw)<=16*1024*1024: raise ValueError('单图必须大于 0 且不超过 16 MiB')
        arg={}
        for i in range(0,len(raw),chunk):
            part=raw[i:i+chunk]; last=i+len(part)==len(raw)
            r=self.tool('upload_image',data=base64.b64encode(part).decode(),final=last,**arg)['structuredContent']
            if last and r['complete']: return r['image_id']
            if r.get('next_offset')!=i+len(part): raise ValueError('请重新上传：接收长度不匹配')
            arg={'offset':r['next_offset'],'upload_id':r['upload_id']}
        raise ValueError('请重新上传：未收到完整图片确认')

def main():
    parser=argparse.ArgumentParser(description='将明确选取的图片发送给同机映简，仅使用本机回环连接。')
    parser.add_argument('file',type=pathlib.Path)
    parser.add_argument('--mode',choices=['import_image','add_image','replace_background'],default='import_image')
    parser.add_argument('--replace',action='store_true',help='确认放弃已有编辑和撤销历史，仅适用于新画布')
    args=parser.parse_args()
    if not args.file.is_file(): parser.error('请选择可读取的图片文件')
    if args.replace and args.mode!='import_image': parser.error('只有新建画布可以传 --replace')
    with args.file.open('rb') as f: raw=f.read(16*1024*1024+1)
    token=getpass.getpass('映简 Bearer 密钥: ') if sys.stdin.isatty() else sys.stdin.readline().strip()
    if not token: parser.error('请在本机交互终端输入密钥，或由客户端安全传入')
    client=Luma(token)
    st=client.tool('status')['structuredContent']
    if args.mode=='import_image' and st.get('has_edits') and not args.replace:
        parser.error('请先保存画布；仅在确认放弃编辑后使用 --replace')
    image_id=client.upload(raw)
    extra={'replace':True} if args.replace else {}
    result=client.tool(args.mode,image_id=image_id,**extra)
    print(json.dumps(result['structuredContent'],ensure_ascii=False))
if __name__=='__main__':
    try: main()
    except (OSError,ValueError,http.client.HTTPException) as e: sys.exit(str(e))
