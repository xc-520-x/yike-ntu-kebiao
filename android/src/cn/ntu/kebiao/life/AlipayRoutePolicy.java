package cn.ntu.kebiao.life;

/** The order-specific backend route controls availability, not an optional device summary. */
final class AlipayRoutePolicy {
    static boolean supports(int method,boolean canChecked,String thirdChannel,int thirdMethod){
        if(method!=13||!canChecked)return false;
        String channel=thirdChannel==null?"":thirdChannel;
        if(!channel.isEmpty()&&!"AliPay".equals(channel))return false;
        return thirdMethod!=1516||"AliPay".equals(channel);
    }
}
