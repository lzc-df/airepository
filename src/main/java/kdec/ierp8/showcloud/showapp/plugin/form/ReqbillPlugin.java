package kdec.ierp8.showcloud.showapp.plugin.form;

import kd.bos.bill.AbstractBillPlugIn;
import kd.sdk.plugin.Plugin;

import java.util.EventObject;

/**
 * 单据界面插件
 */
public class ReqbillPlugin extends AbstractBillPlugIn implements Plugin {
    @Override
    public void afterBindData(EventObject e) {
        this.getView().showMessage("你好");
        super.afterBindData(e);
    }
}