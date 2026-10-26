package br.com.gabinetedigital.activity;

public record CreateActivity(String title,String description,String kind,String startsAt,String endsAt,
                             String date,String timeZone,Boolean notifyEnabled,Integer reminderMinutesBefore,
                             java.util.UUID activityId) {}
