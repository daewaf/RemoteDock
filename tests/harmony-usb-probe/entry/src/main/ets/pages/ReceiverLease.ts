export interface InterfaceOps<T> {
  claim(iface: T): number;
  release(iface: T): number;
  close(): number;
}

// A lease owns one open device pipe. If any interface fails, undo earlier claims
// in reverse order, then close the pipe even if an individual release fails.
export class ReceiverLease<T> {
  private ops: InterfaceOps<T>;
  private held: T[] = [];
  private closed: boolean = false;

  constructor(ops: InterfaceOps<T>) { this.ops = ops; }

  acquire(interfaces: T[]): void {
    if (this.closed || this.held.length > 0) throw new Error('设备占用状态已变化');
    try {
      for (const iface of interfaces) {
        const result = this.ops.claim(iface);
        if (result !== 0) throw new Error('接口申请失败，返回 ' + result);
        this.held.push(iface);
      }
    } catch (error) {
      const cleanup = this.release();
      throw new Error(String(error) + (cleanup.length > 0 ? '。' + cleanup : ''));
    }
  }

  release(): string {
    if (this.closed) return '';
    const errors: string[] = [];
    for (let i = this.held.length - 1; i >= 0; i--) {
      try {
        const rc = this.ops.release(this.held[i]);
        if (rc === 0) this.held.splice(i, 1);
        else errors.push('释放接口返回 ' + rc);
      } catch (error) { errors.push(String(error)); }
    }
    try {
      const rc = this.ops.close();
      if (rc === 0) this.closed = true;
      else errors.push('关闭设备返回 ' + rc);
    } catch (error) { errors.push(String(error)); }
    if (this.closed) this.held = [];
    return errors.join('，');
  }

  isClosed(): boolean { return this.closed; }
}
