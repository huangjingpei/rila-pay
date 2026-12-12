package com.graddu.rilapay.channel.model;

import com.graddu.rilapay.domain.enums.BillType;
import com.graddu.rilapay.domain.enums.Channel;

import java.time.LocalDate;

public record BillCommand(LocalDate billDate, Channel channel, BillType billType) {
}
