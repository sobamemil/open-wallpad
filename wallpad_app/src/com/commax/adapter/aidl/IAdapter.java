package com.commax.adapter.aidl;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

public interface IAdapter extends IInterface {
    int sendToPAM(String str) throws RemoteException;

    abstract class Stub extends Binder implements IAdapter {
        private static final String DESCRIPTOR = "com.commax.adapter.aidl.IAdapter";
        static final int TRANSACTION_sendToPAM = 1;

        public Stub() {
            attachInterface(this, DESCRIPTOR);
        }

        public static IAdapter asInterface(IBinder binder) {
            if (binder == null) {
                return null;
            }
            IInterface iin = binder.queryLocalInterface(DESCRIPTOR);
            if (iin instanceof IAdapter) {
                return (IAdapter) iin;
            }
            return new Proxy(binder);
        }

        @Override
        public IBinder asBinder() {
            return this;
        }

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == TRANSACTION_sendToPAM) {
                data.enforceInterface(DESCRIPTOR);
                int result = sendToPAM(data.readString());
                reply.writeNoException();
                reply.writeInt(result);
                return true;
            }
            if (code == INTERFACE_TRANSACTION) {
                reply.writeString(DESCRIPTOR);
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }

        private static class Proxy implements IAdapter {
            private final IBinder mRemote;

            Proxy(IBinder remote) {
                mRemote = remote;
            }

            @Override
            public IBinder asBinder() {
                return mRemote;
            }

            @Override
            public int sendToPAM(String str) throws RemoteException {
                Parcel _data = Parcel.obtain();
                Parcel _reply = Parcel.obtain();
                try {
                    _data.writeInterfaceToken(DESCRIPTOR);
                    _data.writeString(str);
                    mRemote.transact(TRANSACTION_sendToPAM, _data, _reply, 0);
                    _reply.readException();
                    return _reply.readInt();
                } finally {
                    _reply.recycle();
                    _data.recycle();
                }
            }
        }
    }
}
