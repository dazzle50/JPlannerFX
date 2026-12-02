/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.calendars;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import rjc.jplanner.plan.days.DayType;
import rjc.table.Utils;
import rjc.table.data.types.Date;

/*************************************************************************************************/
/********************************* Single calendar for planning **********************************/
/*************************************************************************************************/

public class Calendar implements WorkingCalendar
{
  private String                 m_name;        // name of calendar
  private Date                   m_cycleAnchor; // anchor date of calendar cycle
  private ArrayList<DayType>     m_normal;      // normal basic cycle days
  private HashMap<Date, DayType> m_exceptions;  // exceptions override normal days

  public enum FIELD
  {
    Name, Anchor, Exceptions, Cycle, Normal
  }

  // unsupported contributing weights are calculation limits, distinct from invalid method arguments.
  public static final class EquivalentDayPrecisionException extends IllegalArgumentException
  {
    private static final long serialVersionUID = 1L; // exception serialization version

    /*************************************** constructor *****************************************/
    EquivalentDayPrecisionException( String message )
    {
      // record the unsupported equivalent-day precision that stopped the calculation
      super( message );
    }
  }

  /**************************************** constructor ******************************************/
  public Calendar( DayType day )
  {
    // construct simple new calendar
    m_name = "New";
    m_cycleAnchor = Date.of( 2000, 1, 1 );
    m_normal = new ArrayList<>();
    m_normal.add( day );
    m_exceptions = new HashMap<>();
  }

  /**************************************** constructor ******************************************/
  public Calendar( String name, Date date, DayType... normal )
  {
    // construct new calendar
    m_name = name;
    m_cycleAnchor = date;
    m_normal = new ArrayList<>( Arrays.asList( normal ) );
    m_exceptions = new HashMap<>();
  }

  /**************************************** addException *****************************************/
  public void addException( int day, int month, int year, DayType daytype )
  {
    // add exception to this calendar
    m_exceptions.put( Date.of( year, month, day ), daytype );
  }

  /****************************************** toString *******************************************/
  @Override
  public String toString()
  {
    return m_name;
  }

  public String toStringLong()
  {
    return Utils.name( this ) + "[" + m_name + ", " + m_cycleAnchor + ", " + m_normal + "]";
  }

  /******************************************* getName *******************************************/
  public String getName()
  {
    return m_name;
  }

  /****************************************** getAnchor ******************************************/
  public Date getAnchor()
  {
    return m_cycleAnchor;
  }

  /***************************************** getNormals ******************************************/
  public ArrayList<DayType> getNormals()
  {
    return m_normal;
  }

  /**************************************** getExceptions ****************************************/
  public HashMap<Date, DayType> getExceptions()
  {
    return m_exceptions;
  }

  /******************************************* getValue ******************************************/
  public Object getValue( int field )
  {
    // determine which normal field is wanted
    int normal = field >= FIELD.Normal.ordinal() ? field - FIELD.Normal.ordinal() : 0;

    // return value for the different fields
    switch ( FIELD.values()[field - normal] )
    {
      case Name:
        return m_name;
      case Anchor:
        return m_cycleAnchor;
      case Cycle:
        return m_normal.size();
      case Exceptions:
        return m_exceptions.size();
      case Normal:
        return normal < m_normal.size() ? m_normal.get( normal ) : null;
      default:
        throw new IllegalArgumentException( "Unrecognised field " + field );
    }
  }

  /******************************************** isBlank ******************************************/
  public boolean isBlank( int field )
  {
    // normal is blank if beyond cycle
    return field >= FIELD.Normal.ordinal() + m_normal.size();
  }

  /****************************************** setValue *******************************************/
  public String setValue( int field, Object newValue, boolean commit )
  {
    // set/check field value and return null if successful/possible
    int normal = field >= FIELD.Normal.ordinal() ? field - FIELD.Normal.ordinal() : 0;

    switch ( FIELD.values()[field - normal] )
    {
      case Name:
        // new value can be of any type
        String newName = newValue == null ? "" : Utils.clean( newValue.toString() );
        if ( newName.length() < 1 || newName.length() > 40 )
          return "Name length not between 1 and 40 characters";
        if ( commit )
          m_name = newName;
        return null;

      case Anchor:
        // any valid date can be used as cycle anchor
        if ( newValue instanceof Date date )
        {
          if ( commit )
            m_cycleAnchor = date;
          return null;
        }
        return "Not date: " + Utils.objectsString( newValue );

      case Exceptions:
        if ( !( newValue instanceof Map<?, ?> exceptions ) )
          return "Exceptions must be a map of dates to day types";

        // validate all entries before changing the calendar to avoid partial updates
        var replacement = new HashMap<Date, DayType>();
        for ( var entry : exceptions.entrySet() )
        {
          if ( !( entry.getKey() instanceof Date date ) || !( entry.getValue() instanceof DayType day ) )
            return "Each exception requires a date and a day type";
          replacement.put( date, day );
        }
        if ( commit )
        {
          // copy first so caller maps and undo snapshots never become live calendar state
          m_exceptions.clear();
          m_exceptions.putAll( replacement );
        }
        return null;

      case Cycle:
        // check new value is integer and in range
        if ( newValue instanceof Integer length )
        {
          if ( length < 1 || length > 99 )
            return "Value not between 1 and 99";
          if ( commit )
            return "Cannot commit integer";
          return null;
        }

        // check new value is ArrayList<DayType> and reasonable size
        try
        {
          @SuppressWarnings( "unchecked" )
          var newNormal = (ArrayList<DayType>) newValue;
          if ( newNormal.isEmpty() || newNormal.size() > 99 )
            return "Array size not between 1 and 99";
          if ( commit )
            m_normal = newNormal;
          return null;
        }
        catch ( Exception exception )
        {
          return "Invalid: " + Utils.objectsString( newValue ) + " [" + exception + "]";
        }

      default:
        // setting normal day-types
        if ( normal >= m_normal.size() )
          return "Normal beyond cycle length";
        if ( newValue instanceof DayType day )
        {
          if ( commit )
            m_normal.set( normal, day );
          return null;
        }
        return "Not day-type: " + Utils.objectsString( newValue );

    }
  }

  /***************************************** isWorking *******************************************/
  public boolean isWorking( Date date )
  {
    // return whether date is working or not
    return getDayType( date ).hasWorkingTime();
  }

  /***************************************** getDayType ******************************************/
  @Override
  public DayType getDayType( Date date )
  {
    // if exception exists return it, otherwise return normal cycle day
    DayType day = m_exceptions.get( date );
    if ( day != null )
      return day;

    return getNormalDayType( date );
  }

  /************************************** getNormalDayType ***************************************/
  public DayType getNormalDayType( Date date )
  {
    // widen before subtracting so distant dates retain their cycle across the compact date range
    int normal = (int) Math.floorMod( (long) date.getEpochDay() - m_cycleAnchor.getEpochDay(), m_normal.size() );

    return m_normal.get( normal );
  }
}
