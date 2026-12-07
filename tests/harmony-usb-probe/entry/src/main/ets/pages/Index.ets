import usbManager from '@ohos.usbManager';
import { InterfaceOps, ReceiverLease } from './ReceiverLease';

class ReceiverPipe implements InterfaceOps<usbManager.USBInterface> {
  private pipe: usbManager.USBDevicePipe;
  constructor(pipe: usbManager.USBDevicePipe) { this.pipe = pipe; }
  claim(iface: usbManager.USBInterface): number { return usbManager.claimInterface(this.pipe, iface, true); }
  release(iface: usbManager.USBInterface): number { return usbManager.releaseInterface(this.pipe, iface); }
  close(): number { return usbManager.closePipe(this.pipe); }
}

function receiver(): usbManager.USBDevice {
  const devices = usbManager.getDevices().filter((d: usbManager.USBDevice) => d.vendorId === 0x258a && d.productId === 0x0138);
  if (devices.length !== 1) throw new Error('需要恰好一个 258A:0138，当前可见 ' + devices.length + ' 个');
  return devices[0];
}

function receiverInterfaces(d: usbManager.USBDevice): usbManager.USBInterface[] {
  if (d.configs.length !== 1) throw new Error('接收器配置数已变化');
  const interfaces = d.configs[0].interfaces;
  const mouse = interfaces.filter((i: usbManager.USBInterface) => i.id === 0 && i.clazz === 3 && i.subClass === 1 && i.protocol === 2);
  const keyboard = interfaces.filter((i: usbManager.USBInterface) => i.id === 1 && i.clazz === 3 && i.subClass === 1 && i.protocol === 1);
  if (interfaces.length !== 2 || mouse.length !== 1 || keyboard.length !== 1) throw new Error('接收器接口与真机基线不符');
  return [mouse[0], keyboard[0]];
}

@Entry
@Component
struct Index {
  @State message: string = '请保持接收器插在扩展坞上。';
  @State busy: boolean = false;
  @State opened: boolean = false;
  private request: number = 0;
  private timer: number = -1;
  private lease?: ReceiverLease<usbManager.USBInterface>;

  release(): void {
    this.request++;
    if (this.timer >= 0) clearTimeout(this.timer);
    this.timer = -1;
    if (this.lease) {
      const errors = this.lease.release();
      if (this.lease.isClosed()) this.lease = undefined;
      this.message = errors.length > 0 ? errors : '两个接口已释放、设备已关闭。请用实体键鼠确认平板恢复响应。';
    }
    this.opened = this.lease !== undefined;
    this.busy = false;
  }

  onPageHide(): void { this.release(); }
  aboutToDisappear(): void { this.release(); }

  async take(): Promise<void> {
    if (this.busy || this.lease) return;
    const ticket = ++this.request;
    this.busy = true;
    try {
      const previous = receiver();
      receiverInterfaces(previous);
      const allowed = usbManager.hasRight(previous.name) || await usbManager.requestRight(previous.name);
      if (ticket !== this.request) return;
      if (!allowed) throw new Error('USB 访问授权未通过');
      const current = receiver();
      if (previous.name !== current.name || previous.busNum !== current.busNum || previous.devAddress !== current.devAddress) {
        throw new Error('授权期间接收器已变更，请重试');
      }
      const interfaces = receiverInterfaces(current);
      const pipe = usbManager.connectDevice(current);
      this.lease = new ReceiverLease<usbManager.USBInterface>(new ReceiverPipe(pipe));
      this.lease.acquire(interfaces);
      this.opened = true;
      this.message = '两个接口均已声明。请移动实体鼠标并按键，观察平板是否仍响应。30 秒后自动释放。';
      this.timer = setTimeout(() => this.release(), 30000);
    } catch (error) {
      if (ticket === this.request) {
        if (this.lease && this.lease.isClosed()) this.lease = undefined;
        this.opened = this.lease !== undefined;
        this.message = String(error);
      }
    } finally {
      if (ticket === this.request) this.busy = false;
    }
  }

  build() {
    Column({ space: 20 }) {
      Text('接收器独占测试').fontSize(28)
      Text('SINO WEALTH · 258A:0138').fontSize(18)
      Text(this.message).fontSize(16)
      Button('申请鼠标和键盘两个接口').enabled(!this.busy && !this.opened).onClick(() => { this.take(); })
      Button('释放给平板').enabled(this.opened).onClick(() => { this.release(); })
      TextInput({ placeholder: '可用实体键盘在此确认本机输入' })
    }.padding(32).width('100%')
  }
}
